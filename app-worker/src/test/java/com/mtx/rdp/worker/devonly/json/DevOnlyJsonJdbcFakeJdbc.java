package com.mtx.rdp.worker.devonly.json;

import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.exec.ExecTaskStatus;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonFieldMappingCopy;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonSnapshotCopyStatus;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskSnapshotCopy;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskStore;
import com.mtx.rdp.writer.devonly.json.DevOnlyJsonTaskSubmitDraft;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Fake JDBC，覆盖 DEV_ONLY JSON 提交、领取、锁定、登记与完成语句。
 */
final class DevOnlyJsonJdbcFakeJdbc {

    static final Instant MOMENT = Instant.parse("2026-12-02T12:00:00Z");

    static final RawPayloadRef RAW = RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private DevOnlyJsonJdbcFakeJdbc() {
    }

    static DevOnlyJsonTaskStore runningStore(Script script) {
        DevOnlyJsonTaskStore store = new DevOnlyJsonTaskStore(connection(script));
        store.submit(draft(script), publishedSnapshot(script), MOMENT);
        script.pendingTaskId = script.taskId;
        store.claim(script.workerId, MOMENT);
        return store;
    }

    static DevOnlyJsonTaskSubmitDraft draft(Script script) {
        return new DevOnlyJsonTaskSubmitDraft(
                true,
                script.payload,
                RAW,
                "snap-1",
                script.fieldPath,
                script.taskId,
                MOMENT);
    }

    static DevOnlyJsonTaskSnapshotCopy publishedSnapshot(Script script) {
        return new DevOnlyJsonTaskSnapshotCopy(
                "snap-1",
                "rev-1",
                "dev-only-family",
                ExternalContractVersion.declared("dev-only-v1"),
                List.of(entry()),
                script.mappings,
                DevOnlyJsonSnapshotCopyStatus.PUBLISHED);
    }

    static SnapshotContractVersionEntry entry() {
        return new SnapshotContractVersionEntry(
                "snap-1",
                "cv-1",
                com.mtx.rdp.core.contract.ContractFamilyId.of("dev-only-family"),
                ExternalContractVersion.declared("dev-only-v1"));
    }

    static DevOnlyJsonFieldMappingCopy mapping(String fieldPath, boolean allowsNormalization) {
        String proposed = fieldPath.equals("amount") ? "AMT.ORD.ORIGINAL" : "ITEM.NAME";
        return new DevOnlyJsonFieldMappingCopy(fieldPath, proposed, "mv-1", allowsNormalization);
    }

    static Connection connection(Script script) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "getAutoCommit" -> script.autoCommit;
                case "setAutoCommit" -> {
                    script.autoCommit = (Boolean) args[0];
                    yield null;
                }
                case "commit" -> {
                    if (script.commitFailure != null
                            && (script.failCommitAt < 0 || script.commits >= script.failCommitAt)) {
                        throw script.commitFailure;
                    }
                    script.commits++;
                    yield null;
                }
                case "rollback" -> {
                    script.rollbacks++;
                    script.observations.clear();
                    script.normalizations.clear();
                    yield null;
                }
                case "prepareStatement" -> statement(script, (String) args[0]);
                case "close" -> {
                    script.closed = true;
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, handler);
    }

    private static PreparedStatement statement(Script script, String sql) {
        script.sql.add(sql);
        Object[] bound = new Object[16];
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "setString", "setBytes", "setTimestamp", "setInt" -> {
                    bound[(Integer) args[0]] = args[1];
                    yield null;
                }
                case "setNull" -> {
                    bound[(Integer) args[0]] = null;
                    yield null;
                }
                case "executeUpdate" -> update(script, sql, bound);
                case "executeQuery" -> query(script, sql, bound);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, handler);
    }

    private static int update(Script script, String sql, Object[] bound) throws SQLException {
        if (DevOnlyJsonJdbcSqlProbe.insertTask(sql)
                || DevOnlyJsonJdbcSqlProbe.insertContract(sql)
                || DevOnlyJsonJdbcSqlProbe.insertMapping(sql)) {
            return 1;
        }
        if (DevOnlyJsonJdbcSqlProbe.markRunning(sql)) {
            return 1;
        }
        if (DevOnlyJsonJdbcSqlProbe.insertObservation(sql)) {
            ObservationRow row = observationRow(bound);
            if (script.observations.stream().anyMatch(existing -> existing.sameIdentity(row))) {
                throw duplicateKey();
            }
            script.observations.add(row);
            return 1;
        }
        if (DevOnlyJsonJdbcSqlProbe.insertNormalization(sql)) {
            if (script.failNormalizationInsert) {
                throw new SQLException("insert normalization");
            }
            NormalizationRow row = normalizationRow(bound);
            if (script.normalizations.stream().anyMatch(existing -> existing.sameIdentity(row))) {
                throw duplicateKey();
            }
            script.normalizations.add(row);
            return 1;
        }
        if (DevOnlyJsonJdbcSqlProbe.completeTask(sql) || DevOnlyJsonJdbcSqlProbe.failTask(sql)) {
            return 1;
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet query(Script script, String sql, Object[] bound) {
        if (DevOnlyJsonJdbcSqlProbe.lockObservation(sql)) {
            ObservationRow key = new ObservationRow(bytes(bound[1]), bytes(bound[2]), bytes(bound[3]), bytes(bound[4]), "", new byte[0]);
            ObservationRow found = script.observations.stream().filter(row -> row.sameIdentity(key)).findFirst().orElse(null);
            return observationResult(found);
        }
        if (DevOnlyJsonJdbcSqlProbe.lockNormalization(sql)) {
            NormalizationRow key = normalizationRow(bound);
            NormalizationRow found = script.normalizations.stream().filter(row -> row.sameIdentity(key)).findFirst().orElse(null);
            return normalizationResult(found);
        }
        if (DevOnlyJsonJdbcSqlProbe.taskExists(sql)) {
            return singleRow(script.taskExists ? 1 : 0, (column, row) -> null);
        }
        if (DevOnlyJsonJdbcSqlProbe.lockPending(sql)) {
            return singleRow(script.pendingTaskId != null ? 1 : 0, (column, row) -> column == 1 ? script.pendingTaskId : null);
        }
        if (DevOnlyJsonJdbcSqlProbe.lockRunning(sql)
                || DevOnlyJsonJdbcSqlProbe.selectTask(sql)
                || DevOnlyJsonJdbcSqlProbe.selectContracts(sql)
                || DevOnlyJsonJdbcSqlProbe.selectMappings(sql)) {
            return taskResult(script, sql);
        }
        throw new UnsupportedOperationException(sql);
    }

    private static ResultSet taskResult(Script script, String sql) {
        int rows = DevOnlyJsonJdbcSqlProbe.selectMappings(sql) ? script.mappings.size() : 1;
        int[] remaining = new int[] {rows};
        int[] mappingIndex = new int[] {-1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> {
                    if (remaining[0] <= 0) {
                        yield false;
                    }
                    remaining[0]--;
                    if (DevOnlyJsonJdbcSqlProbe.selectMappings(sql)) {
                        mappingIndex[0]++;
                    }
                    yield true;
                }
                case "getString" -> taskText(script, sql, (Integer) args[0], Math.max(mappingIndex[0], 0));
                case "getInt" -> {
                    int column = (Integer) args[0];
                    if (DevOnlyJsonJdbcSqlProbe.selectContracts(sql) && column == 4) {
                        yield 0;
                    }
                    if (DevOnlyJsonJdbcSqlProbe.selectMappings(sql) && column == 4) {
                        yield script.mappings.get(Math.max(mappingIndex[0], 0)).allowsNormalization() ? 1 : 0;
                    }
                    if ((DevOnlyJsonJdbcSqlProbe.lockRunning(sql) || DevOnlyJsonJdbcSqlProbe.selectTask(sql))
                            && column == 2) {
                        yield 1;
                    }
                    if ((DevOnlyJsonJdbcSqlProbe.lockRunning(sql) || DevOnlyJsonJdbcSqlProbe.selectTask(sql))
                            && column == 15) {
                        yield 0;
                    }
                    yield 1;
                }
                case "getBytes" -> {
                    int column = (Integer) args[0];
                    if ((DevOnlyJsonJdbcSqlProbe.lockRunning(sql) || DevOnlyJsonJdbcSqlProbe.selectTask(sql))
                            && column == 4) {
                        yield script.payload;
                    }
                    yield RAW.toBytes();
                }
                case "getTimestamp" -> Timestamp.from(MOMENT);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static String taskText(Script script, String sql, int column, int mappingRow) {
        if (DevOnlyJsonJdbcSqlProbe.selectMappings(sql)) {
            DevOnlyJsonFieldMappingCopy mapping = script.mappings.get(mappingRow);
            return switch (column) {
                case 1 -> mapping.sourceFieldPath();
                case 2 -> mapping.proposedType();
                case 3 -> mapping.mappingVersionId();
                default -> throw new UnsupportedOperationException();
            };
        }
        if (DevOnlyJsonJdbcSqlProbe.selectContracts(sql)) {
            return switch (column) {
                case 1 -> "snap-1";
                case 2 -> "cv-1";
                case 3 -> "dev-only-family";
                default -> "dev-only-v1";
            };
        }
        return switch (column) {
            case 1 -> script.taskId;
            case 5 -> script.fieldPath;
            case 7 -> "RUNNING";
            case 8 -> script.workerId;
            case 12 -> "snap-1";
            case 13 -> "rev-1";
            case 14 -> "dev-only-family";
            case 16 -> "dev-only-v1";
            default -> "dev-only-v1";
        };
    }

    private static ResultSet observationResult(ObservationRow row) {
        int[] left = new int[] {row == null ? 0 : 1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> left[0]-- > 0;
                case "getBytes" -> switch ((Integer) args[0]) {
                    case 1 -> row.ref;
                    case 2 -> row.snapshot;
                    case 3 -> row.contract;
                    case 4 -> row.fieldPath;
                    case 6 -> row.digest;
                    default -> throw new UnsupportedOperationException();
                };
                case "getString" -> row.status;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static ResultSet normalizationResult(NormalizationRow row) {
        int[] left = new int[] {row == null ? 0 : 1};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> left[0]-- > 0;
                case "getBytes" -> switch ((Integer) args[0]) {
                    case 1 -> row.ref;
                    case 2 -> row.snapshot;
                    case 3 -> row.contract;
                    case 4 -> row.fieldPath;
                    case 6 -> row.normalizationVersion;
                    case 8 -> row.conversionVersion;
                    case 9 -> row.digest;
                    default -> throw new UnsupportedOperationException();
                };
                case "getString" -> (Integer) args[0] == 5 ? row.normalizationStatus : row.conversionStatus;
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    @FunctionalInterface
    private interface RowText {
        Object text(int column, int row);
    }

    private static ResultSet singleRow(int rows, RowText text) {
        int[] remaining = new int[] {rows};
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectCall(proxy, method.getName(), args);
            }
            return switch (method.getName()) {
                case "next" -> {
                    if (remaining[0] <= 0) {
                        yield false;
                    }
                    remaining[0]--;
                    yield true;
                }
                case "getString" -> text.text((Integer) args[0], 0);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method.getName());
            };
        };
        return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[] {ResultSet.class}, handler);
    }

    private static ObservationRow observationRow(Object[] bound) {
        return new ObservationRow(bytes(bound[1]), bytes(bound[2]), bytes(bound[3]), bytes(bound[4]), (String) bound[5], bytes(bound[6]));
    }

    private static NormalizationRow normalizationRow(Object[] bound) {
        return new NormalizationRow(
                bytes(bound[1]),
                bytes(bound[2]),
                bytes(bound[3]),
                bytes(bound[4]),
                (String) bound[5],
                bytes(bound[6]),
                (String) bound[7],
                bytes(bound[8]),
                bytes(bound[9]));
    }

    private static byte[] bytes(Object value) {
        return value == null ? null : ((byte[]) value).clone();
    }

    private static SQLException duplicateKey() {
        return new SQLException("constraint", "23000", DevOnlyJsonJdbcSqlProbe.DUPLICATE_KEY);
    }

    private static Object objectCall(Object proxy, String name, Object[] args) {
        return switch (name) {
            case "toString" -> "fake-jdbc";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> throw new UnsupportedOperationException(name);
        };
    }

    static final class Script {
        final List<String> sql = new ArrayList<>();
        final List<ObservationRow> observations = new ArrayList<>();
        final List<NormalizationRow> normalizations = new ArrayList<>();
        boolean autoCommit = true;
        int commits;
        int rollbacks;
        boolean closed;
        boolean taskExists;
        String pendingTaskId;
        String taskId = "task-1";
        String workerId = "worker-1";
        String fieldPath = "item";
        byte[] payload = "{\"item\":\"tea\"}".getBytes();
        List<DevOnlyJsonFieldMappingCopy> mappings = List.of(mapping("item", true));
        boolean failNormalizationInsert;
        SQLException commitFailure;
        int failCommitAt = -1;
    }

    private record ObservationRow(byte[] ref, byte[] snapshot, byte[] contract, byte[] fieldPath, String status, byte[] digest) {

        private boolean sameIdentity(ObservationRow other) {
            return Arrays.equals(ref, other.ref)
                    && Arrays.equals(snapshot, other.snapshot)
                    && Arrays.equals(contract, other.contract)
                    && Arrays.equals(fieldPath, other.fieldPath);
        }
    }

    private record NormalizationRow(
            byte[] ref,
            byte[] snapshot,
            byte[] contract,
            byte[] fieldPath,
            String normalizationStatus,
            byte[] normalizationVersion,
            String conversionStatus,
            byte[] conversionVersion,
            byte[] digest) {

        private boolean sameIdentity(NormalizationRow other) {
            return Arrays.equals(ref, other.ref)
                    && Arrays.equals(snapshot, other.snapshot)
                    && Arrays.equals(contract, other.contract)
                    && Arrays.equals(fieldPath, other.fieldPath)
                    && Arrays.equals(normalizationVersion, other.normalizationVersion)
                    && Arrays.equals(conversionVersion, other.conversionVersion);
        }
    }
}