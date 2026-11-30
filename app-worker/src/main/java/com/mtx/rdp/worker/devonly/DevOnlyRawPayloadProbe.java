package com.mtx.rdp.worker.devonly;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import com.mtx.rdp.worker.payload.RawPayloadRoundTrip;
import com.mtx.rdp.worker.payload.RawPayloadRoundTripResult;
import com.mtx.rdp.writer.payload.MysqlRawPayloadStore;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * 在本机 DEV_ONLY 库上按阶梯保存并读回原文。
 * <pre>
 * 1. 不进入 Worker 默认启动。只接受 {@link DevOnlyRawPayloadProbeSettings} 允许的回环地址。
 * 2. 保存和读回走 {@link RawPayloadRoundTrip} 与 {@link MysqlRawPayloadStore}。
 * 3. 探针表使用 LONGBLOB，避免把列类型上限当成链路实测上限。这不是正式列类型。
 * 4. 提交结果未知或连接被标成不可复用时，不再对该连接执行任何语句，也不关闭它，避免驱动在关闭时回滚。
 * 5. 清理只删除这张探针表中的行。
 * </pre>
 */
public final class DevOnlyRawPayloadProbe {

    static final int HISTORICAL_OBSERVED_BYTES = 257_398;

    static final int SMALL_BYTES = 16;

    static final int MIB = 1024 * 1024;

    static final String CLEANUP_SQL = "DELETE FROM " + DevOnlyDatabaseName.NAME + "."
            + DevOnlyRawPayloadProbeSettings.TABLE;

    static final String COUNT_SQL = "SELECT COUNT(*) FROM " + DevOnlyDatabaseName.NAME + "."
            + DevOnlyRawPayloadProbeSettings.TABLE;

    private static final int HEAP_STOP_PERCENT = 70;

    private static final String SCRIPT = "dev-only/raw-payload-probe.sql";

    private static final String MATCHED = "匹配";

    private static final String SKIPPED = "跳过";

    private static final String NOT_RUN = "未执行";

    public Report run(DevOnlyRawPayloadProbeSettings settings) {
        String driverVersion = driverVersion();
        long heapMax = heap().getMax();
        Connection working = connect(settings);
        boolean abandon = false;
        List<CaseResult> cases = new ArrayList<>();
        String version = "";
        long packet = 0;
        int leftover = 0;
        String nullOutcome = "";
        String runDetail = "";
        try {
            try {
                applySchema(working);
                version = queryString(working, "SELECT VERSION()");
                packet = queryLong(working, "SELECT @@session.max_allowed_packet");
                leftover = count(working);
                if (leftover > 0) {
                    deleteRows(working);
                }
                RecordingStore store = new RecordingStore(new MysqlRawPayloadStore(
                        working, DevOnlyRawPayloadProbeSettings.TABLE));
                RawPayloadRoundTrip roundTrip = new RawPayloadRoundTrip();
                RawPayloadRoundTripResult nullResult = roundTrip.check(null, store);
                nullOutcome = outcomeOf(nullResult);
                if (store.lastSave != null) {
                    throw new IllegalStateException("null 进入了保存");
                }
                runLadder(roundTrip, store, cases, packet, heapMax, settings.password());
                abandon = store.abandoned;
            } catch (SQLException exception) {
                runDetail = safe(exception.getMessage(), settings.password());
            }
        } finally {
            if (!abandon) {
                String closeDetail = closeQuietly(working, settings.password());
                if (!closeDetail.isBlank()) {
                    runDetail = join(runDetail, closeDetail);
                }
            }
        }
        Cleanup cleanup = cleanup(settings);
        return new Report(version, driverVersion, packet, heapArguments(), heapMax, leftover,
                nullOutcome, List.copyOf(cases), cleanup.before(), cleanup.after(), cleanup.cleaned(),
                join(runDetail, cleanup.detail()));
    }

    static List<PlannedCase> plan(long maxAllowedPacket) {
        if (maxAllowedPacket <= 0) {
            throw new IllegalArgumentException("max_allowed_packet 必须为正数");
        }
        List<PlannedCase> cases = new ArrayList<>();
        cases.add(PlannedCase.ready("empty", 0, Kind.EMPTY));
        byte[] special = specialBytes();
        cases.add(PlannedCase.ready("special-bytes", special.length, Kind.SPECIAL));
        cases.add(PlannedCase.ready("small", SMALL_BYTES, Kind.PATTERN));
        cases.add(PlannedCase.ready("small-repeat", SMALL_BYTES, Kind.PATTERN));
        addSized(cases, "historical-observed", HISTORICAL_OBSERVED_BYTES, maxAllowedPacket);
        addSized(cases, "1mib", MIB, maxAllowedPacket);
        addSized(cases, "4mib", 4 * MIB, maxAllowedPacket);
        addSized(cases, "16mib", 16 * MIB, maxAllowedPacket);
        addSized(cases, "32mib", 32 * MIB, maxAllowedPacket);
        return List.copyOf(cases);
    }

    static byte[] payload(PlannedCase planned) {
        return switch (planned.kind()) {
            case EMPTY -> new byte[0];
            case SPECIAL -> specialBytes();
            case PATTERN -> pattern(planned.length());
            case SKIP -> throw new IllegalArgumentException("跳过的阶梯不生成报文");
        };
    }

    static boolean mustAbandon(RawPayloadRoundTripResult result) {
        if (result instanceof RawPayloadRoundTripResult.CommitUnknown
                || result instanceof RawPayloadRoundTripResult.ConnectionDiscarded) {
            return true;
        }
        return result instanceof RawPayloadRoundTripResult.SaveFailed failed && !failed.connectionReusable();
    }

    static boolean heapPressure(long used, long max) {
        return max > 0 && used > (max / 100) * HEAP_STOP_PERCENT;
    }

    private static void runLadder(
            RawPayloadRoundTrip roundTrip,
            RecordingStore store,
            List<CaseResult> cases,
            long packet,
            long heapMax,
            String password) {
        boolean stopLarger = false;
        String stopDetail = "";
        for (PlannedCase planned : plan(packet)) {
            if (stopLarger) {
                cases.add(CaseResult.notRun(planned, stopDetail));
                continue;
            }
            if (planned.kind() == Kind.SKIP) {
                cases.add(CaseResult.skipped(planned, planned.skipReason()));
                stopLarger = true;
                stopDetail = planned.skipReason();
                continue;
            }
            MemoryUsage before = heap();
            if (heapPressure(before.getUsed(), before.getMax())) {
                stopDetail = "堆占用已达到最大堆的 " + HEAP_STOP_PERCENT + "%，停止更大阶梯";
                cases.add(CaseResult.notRun(planned, stopDetail));
                stopLarger = true;
                continue;
            }
            if (planned.length() > 0 && heapMax > 0 && planned.length() > heapMax / 4) {
                stopDetail = "报文超过最大堆的四分之一，不分配";
                cases.add(CaseResult.skipped(planned, stopDetail));
                stopLarger = true;
                continue;
            }
            byte[] body = payload(planned);
            String digest = sha256(body);
            long started = System.nanoTime();
            RawPayloadRoundTripResult result = roundTrip.check(body, store);
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            MemoryUsage after = heap();
            CaseResult recorded = CaseResult.measured(planned, result, digest, elapsed, before.getUsed(),
                    after.getUsed(), password);
            cases.add(recorded);
            if (mustAbandon(result) || (store.lastSave != null && !store.lastSave.connectionReusable())) {
                store.abandoned = true;
                stopLarger = true;
                stopDetail = "连接不可继续复用，已停止后续阶梯，且未关闭该连接";
                continue;
            }
            if (!(result instanceof RawPayloadRoundTripResult.Matched)) {
                stopLarger = true;
                stopDetail = "前一级没有匹配，停止更大阶梯";
            }
        }
    }

    private static String join(String first, String second) {
        if (first == null || first.isBlank()) {
            return second == null ? "" : second;
        }
        if (second == null || second.isBlank()) {
            return first;
        }
        return first + "；" + second;
    }

    private Cleanup cleanup(DevOnlyRawPayloadProbeSettings settings) {
        try (Connection connection = connect(settings)) {
            if (!tablePresent(connection)) {
                return new Cleanup(0, 0, true, "探针表不存在");
            }
            int before = count(connection);
            deleteRows(connection);
            int after = count(connection);
            return new Cleanup(before, after, after == 0, after == 0 ? "" : "清理后仍有探针行");
        } catch (SQLException exception) {
            return new Cleanup(-1, -1, false, safe(exception.getMessage(), settings.password()));
        }
    }

    private static void addSized(List<PlannedCase> cases, String name, int length, long maxAllowedPacket) {
        if (length >= maxAllowedPacket) {
            cases.add(PlannedCase.skip(name, length, "不小于 max_allowed_packet，不发送"));
            return;
        }
        cases.add(PlannedCase.ready(name, length, Kind.PATTERN));
    }

    private static byte[] specialBytes() {
        byte[] text = "订单".getBytes(StandardCharsets.UTF_8);
        byte[] body = new byte[text.length + 4];
        body[0] = (byte) 0xff;
        body[1] = (byte) 0xfe;
        body[2] = 0;
        body[3] = 0;
        System.arraycopy(text, 0, body, 4, text.length);
        return body;
    }

    private static byte[] pattern(int length) {
        byte[] body = new byte[length];
        for (int index = 0; index < length; index++) {
            body[index] = (byte) ((index * 31 + 17) & 0xff);
        }
        return body;
    }

    private static String sha256(byte[] body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    private void applySchema(Connection connection) throws SQLException {
        String database = DevOnlyDatabaseName.NAME;
        String sql = read(SCRIPT).replace("__DEV_ONLY_DATABASE__", database).trim();
        String expected = "CREATE TABLE IF NOT EXISTS " + database + "." + DevOnlyRawPayloadProbeSettings.TABLE;
        if (!sql.startsWith("--") || !sql.contains(expected) || sql.contains("DELETE") || sql.contains("DROP")) {
            throw new IllegalStateException("探针脚本不是预期的 DEV_ONLY 建表语句");
        }
        try (Statement statement = connection.createStatement()) {
            for (String command : sql.split(";")) {
                String executable = stripComments(command).trim();
                if (!executable.isEmpty()) {
                    statement.execute(executable);
                }
            }
        }
    }

    private static boolean tablePresent(Connection connection) throws SQLException {
        String sql = """
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = ? AND table_name = ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, DevOnlyDatabaseName.NAME);
            statement.setString(2, DevOnlyRawPayloadProbeSettings.TABLE);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() && rows.getInt(1) == 1;
            }
        }
    }

    private static int count(Connection connection) throws SQLException {
        return (int) queryLong(connection, COUNT_SQL);
    }

    private static void deleteRows(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(CLEANUP_SQL);
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            if (!rows.next()) {
                return "";
            }
            return rows.getString(1);
        }
    }

    private static long queryLong(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            if (!rows.next()) {
                throw new IllegalStateException("查询没有返回值");
            }
            return rows.getLong(1);
        }
    }

    private Connection connect(DevOnlyRawPayloadProbeSettings settings) {
        String url = "jdbc:mysql://" + settings.host() + ":" + settings.port() + "/" + settings.database()
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&connectionTimeZone=UTC";
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
            Properties properties = new Properties();
            properties.setProperty("user", settings.user());
            properties.setProperty("password", settings.password());
            return DriverManager.getConnection(url, properties);
        } catch (ClassNotFoundException | SQLException exception) {
            throw new IllegalStateException("连接本机 DEV_ONLY MySQL 失败: "
                    + safe(exception.getMessage(), settings.password()), exception);
        }
    }

    private static String closeQuietly(Connection connection, String password) {
        try {
            connection.close();
            return "";
        } catch (SQLException exception) {
            return "关闭探针连接失败: " + safe(exception.getMessage(), password);
        }
    }

    private static String driverVersion() {
        try {
            Class<?> driver = Class.forName("com.mysql.cj.jdbc.Driver");
            String version = driver.getPackage().getImplementationVersion();
            return version == null ? "未知" : version;
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException("缺少 Connector/J", exception);
        }
    }

    private static MemoryUsage heap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
    }

    private static String heapArguments() {
        List<String> found = new ArrayList<>();
        for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (argument.startsWith("-Xmx") || argument.startsWith("-Xms")
                    || argument.startsWith("-XX:MaxRAMPercentage")
                    || argument.startsWith("-XX:InitialRAMPercentage")) {
                found.add(argument);
            }
        }
        if (found.isEmpty()) {
            return "启动参数没有 -Xmx、-Xms 或 MaxRAMPercentage";
        }
        return String.join(" ", found);
    }

    private static String outcomeOf(RawPayloadRoundTripResult result) {
        if (result instanceof RawPayloadRoundTripResult.Matched) {
            return MATCHED;
        }
        if (result instanceof RawPayloadRoundTripResult.RejectedBeforeSave) {
            return "保存前拒绝";
        }
        if (result instanceof RawPayloadRoundTripResult.SaveFailed) {
            return "保存失败";
        }
        if (result instanceof RawPayloadRoundTripResult.CommitUnknown) {
            return "提交结果未知";
        }
        if (result instanceof RawPayloadRoundTripResult.ReadFailed) {
            return "读回失败";
        }
        if (result instanceof RawPayloadRoundTripResult.Mismatch) {
            return "不一致";
        }
        if (result instanceof RawPayloadRoundTripResult.ConnectionDiscarded) {
            return "连接丢弃";
        }
        throw new IllegalStateException("未识别的读回结果");
    }

    private static String detailOf(RawPayloadRoundTripResult result) {
        if (result instanceof RawPayloadRoundTripResult.Matched matched) {
            return matched.reference().text();
        }
        if (result instanceof RawPayloadRoundTripResult.RejectedBeforeSave rejected) {
            return rejected.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.SaveFailed failed) {
            return failed.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.CommitUnknown unknown) {
            return unknown.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.ReadFailed failed) {
            return failed.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.Mismatch mismatch) {
            return mismatch.detail();
        }
        if (result instanceof RawPayloadRoundTripResult.ConnectionDiscarded discarded) {
            return discarded.reference().text();
        }
        return "";
    }

    private static String read(String resource) {
        try (var input = DevOnlyRawPayloadProbe.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException("缺少脚本 " + resource);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("读取探针脚本失败", exception);
        }
    }

    private static String stripComments(String command) {
        StringBuilder sql = new StringBuilder();
        for (String line : command.split("\n")) {
            if (!line.trim().startsWith("--")) {
                sql.append(line).append('\n');
            }
        }
        return sql.toString();
    }

    private static String safe(String message, String password) {
        if (message == null) {
            return "";
        }
        if (password == null || password.isBlank()) {
            return message;
        }
        return message.replace(password, "***");
    }

    private enum Kind {
        EMPTY, SPECIAL, PATTERN, SKIP
    }

    record PlannedCase(String name, int length, Kind kind, String skipReason) {

        static PlannedCase ready(String name, int length, Kind kind) {
            return new PlannedCase(name, length, kind, "");
        }

        static PlannedCase skip(String name, int length, String reason) {
            return new PlannedCase(name, length, Kind.SKIP, reason);
        }
    }

    public record CaseResult(
            String name,
            int length,
            String outcome,
            String sha256,
            boolean bytesEqual,
            long elapsedMillis,
            long heapUsedBefore,
            long heapUsedAfter,
            String detail) {

        static CaseResult measured(
                PlannedCase planned,
                RawPayloadRoundTripResult result,
                String sha256,
                long elapsedMillis,
                long heapUsedBefore,
                long heapUsedAfter,
                String password) {
            boolean matched = result instanceof RawPayloadRoundTripResult.Matched;
            return new CaseResult(planned.name(), planned.length(), outcomeOf(result), sha256, matched,
                    elapsedMillis, heapUsedBefore, heapUsedAfter, safe(detailOf(result), password));
        }

        static CaseResult skipped(PlannedCase planned, String detail) {
            return new CaseResult(planned.name(), planned.length(), SKIPPED, "", false, 0, 0, 0, detail);
        }

        static CaseResult notRun(PlannedCase planned, String detail) {
            return new CaseResult(planned.name(), planned.length(), NOT_RUN, "", false, 0, 0, 0, detail);
        }

        boolean matched() {
            return MATCHED.equals(outcome);
        }
    }

    public record Report(
            String serverVersion,
            String connectorVersion,
            long maxAllowedPacket,
            String heapArguments,
            long heapMaxBytes,
            int leftoverRowsRemoved,
            String nullOutcome,
            List<CaseResult> cases,
            int rowsBeforeCleanup,
            int rowsAfterCleanup,
            boolean cleaned,
            String cleanupDetail) {

        public String toDisplayString() {
            StringBuilder text = new StringBuilder();
            text.append("serverVersion=").append(serverVersion).append('\n');
            text.append("connectorVersion=").append(connectorVersion).append('\n');
            text.append("maxAllowedPacket=").append(maxAllowedPacket).append('\n');
            text.append("heapArguments=").append(heapArguments).append('\n');
            text.append("heapMaxBytes=").append(heapMaxBytes).append('\n');
            text.append("leftoverRowsRemoved=").append(leftoverRowsRemoved).append('\n');
            text.append("nullOutcome=").append(nullOutcome).append('\n');
            for (CaseResult item : cases) {
                text.append("case=").append(item.name())
                        .append(" length=").append(item.length())
                        .append(" outcome=").append(item.outcome())
                        .append(" sha256=").append(item.sha256())
                        .append(" bytesEqual=").append(item.bytesEqual())
                        .append(" elapsedMillis=").append(item.elapsedMillis())
                        .append(" heapBefore=").append(item.heapUsedBefore())
                        .append(" heapAfter=").append(item.heapUsedAfter())
                        .append(" detail=").append(item.detail())
                        .append('\n');
            }
            text.append("rowsBeforeCleanup=").append(rowsBeforeCleanup).append('\n');
            text.append("rowsAfterCleanup=").append(rowsAfterCleanup).append('\n');
            text.append("cleaned=").append(cleaned).append('\n');
            if (!cleanupDetail.isBlank()) {
                text.append("cleanupDetail=").append(cleanupDetail).append('\n');
            }
            return text.toString();
        }
    }

    private record Cleanup(int before, int after, boolean cleaned, String detail) {
    }

    private static final class RecordingStore implements RawPayloadStore {

        private final RawPayloadStore delegate;

        private RawPayloadSaveResult lastSave;

        private boolean abandoned;

        private RecordingStore(RawPayloadStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public RawPayloadSaveResult save(byte[] payload) {
            if (abandoned) {
                throw new IllegalStateException("连接已丢弃，不能继续保存");
            }
            lastSave = delegate.save(payload);
            return lastSave;
        }

        @Override
        public RawPayloadReadResult read(RawPayloadRef reference) {
            if (abandoned) {
                throw new IllegalStateException("连接已丢弃，不能继续读取");
            }
            return delegate.read(reference);
        }
    }
}
