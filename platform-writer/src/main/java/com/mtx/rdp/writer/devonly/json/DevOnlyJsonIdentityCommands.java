package com.mtx.rdp.writer.devonly.json;

import com.mtx.rdp.core.standardization.ContentDigest;
import com.mtx.rdp.core.standardization.ConversionRuleVersion;
import com.mtx.rdp.core.standardization.FieldFact;
import com.mtx.rdp.core.standardization.NormalizationIdentity;
import com.mtx.rdp.core.standardization.NormalizationRuleVersion;
import com.mtx.rdp.core.standardization.ObservationIdentity;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.Arrays;

/**
 * 在调用方已经打开的执行事务里写观察和标准化。本类不提交、不回滚。
 */
final class DevOnlyJsonIdentityCommands {

    static final int SNAPSHOT_ID_MAX_BYTES = 128;

    static final int CONTRACT_VERSION_ID_MAX_BYTES = 128;

    static final int FIELD_PATH_MAX_BYTES = 512;

    static final int RULE_VERSION_MAX_BYTES = 128;

    private static final String REJECT_MISSING = "标准化身份缺少已登记的字段事实";

    private static final String REJECT_NOT_MAPPED = "UNMAPPED 与 CONFLICT 不产生标准化身份";

    private DevOnlyJsonIdentityCommands() {
    }

    static DevOnlyJsonObservationWriteResult insertObservation(Connection connection, FieldFact fact) throws SQLException {
        ObservationKey key = observationKey(fact.observationIdentity());
        try {
            insertObservationRow(connection, fact, key);
            return new DevOnlyJsonObservationWriteResult.Inserted();
        } catch (SQLException exception) {
            if (!duplicateKey(exception)) {
                throw exception;
            }
            return classifyObservation(connection, fact, key);
        }
    }

    static DevOnlyJsonNormalizationWriteResult insertNormalization(
            Connection connection, NormalizationIdentity identity, ContentDigest contentDigest, String taskId)
            throws SQLException {
        ObservationKey observationKey = observationKey(identity.observationIdentity());
        LockedObservation locked = lockObservation(connection, observationKey);
        if (locked == null) {
            return new DevOnlyJsonNormalizationWriteResult.Rejected(REJECT_MISSING);
        }
        if (!"MAPPED".equals(locked.executionStatus())) {
            return new DevOnlyJsonNormalizationWriteResult.Rejected(REJECT_NOT_MAPPED);
        }
        RuleColumns normalization = normalizationRule(identity.normalizationRuleVersion());
        RuleColumns conversion = conversionRule(identity.conversionRuleVersion());
        NormalizationKey key = new NormalizationKey(observationKey, normalization, conversion);
        try {
            insertNormalizationRow(connection, key, contentDigest, taskId);
            return new DevOnlyJsonNormalizationWriteResult.Inserted();
        } catch (SQLException exception) {
            if (!duplicateKey(exception)) {
                throw exception;
            }
            return classifyNormalization(connection, key, contentDigest);
        }
    }

    private static DevOnlyJsonObservationWriteResult classifyObservation(
            Connection connection, FieldFact fact, ObservationKey key) throws SQLException {
        LockedObservation locked = lockObservation(connection, key);
        if (locked == null || !key.matches(locked)) {
            throw new SQLException("观察身份冲突后没有读到同一条身份");
        }
        if (fact.executionStatus().name().equals(locked.executionStatus())
                && Arrays.equals(fact.contentDigest().value(), locked.contentDigest())) {
            return new DevOnlyJsonObservationWriteResult.Existing();
        }
        return new DevOnlyJsonObservationWriteResult.Conflict();
    }

    private static DevOnlyJsonNormalizationWriteResult classifyNormalization(
            Connection connection, NormalizationKey key, ContentDigest contentDigest) throws SQLException {
        LockedNormalization locked = lockNormalization(connection, key);
        if (locked == null || !key.matches(locked)) {
            throw new SQLException("标准化身份冲突后没有读到同一条身份");
        }
        if (Arrays.equals(contentDigest.value(), locked.contentDigest())) {
            return new DevOnlyJsonNormalizationWriteResult.Existing();
        }
        return new DevOnlyJsonNormalizationWriteResult.Conflict();
    }

    private static void insertObservationRow(Connection connection, FieldFact fact, ObservationKey key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonIdentitySql.INSERT_OBSERVATION)) {
            statement.setBytes(1, key.rawPayloadRef());
            statement.setBytes(2, key.snapshotId());
            statement.setBytes(3, key.contractVersionId());
            statement.setBytes(4, key.fieldPath());
            statement.setString(5, fact.executionStatus().name());
            statement.setBytes(6, fact.contentDigest().value());
            statement.setString(7, fact.taskId());
            statement.setTimestamp(8, Timestamp.from(fact.observedAt()));
            statement.setString(9, fact.presence().name());
            if (fact.rawText().isPresent()) {
                statement.setBytes(10, utf8(fact.rawText().get(), Integer.MAX_VALUE, false));
            } else {
                statement.setNull(10, Types.VARBINARY);
            }
            setOptional(statement, 11, fact.mappingVersionId().orElse(null));
            setOptional(statement, 12, fact.conflictDecisionId().orElse(null));
            setOptional(statement, 13, fact.proposedType().orElse(null));
            if (statement.executeUpdate() != 1) {
                throw new SQLException("观察插入影响行数不是 1");
            }
        }
    }

    private static void insertNormalizationRow(
            Connection connection, NormalizationKey key, ContentDigest contentDigest, String taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonIdentitySql.INSERT_NORMALIZATION)) {
            bindNormalizationKey(statement, key);
            statement.setBytes(9, contentDigest.value());
            statement.setString(10, taskId);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("标准化插入影响行数不是 1");
            }
        }
    }

    private static LockedObservation lockObservation(Connection connection, ObservationKey key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonIdentitySql.LOCK_OBSERVATION)) {
            statement.setBytes(1, key.rawPayloadRef());
            statement.setBytes(2, key.snapshotId());
            statement.setBytes(3, key.contractVersionId());
            statement.setBytes(4, key.fieldPath());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                LockedObservation locked = new LockedObservation(
                        rows.getBytes(1),
                        rows.getBytes(2),
                        rows.getBytes(3),
                        rows.getBytes(4),
                        rows.getString(5),
                        rows.getBytes(6));
                if (rows.next()) {
                    throw new SQLException("观察身份锁定了多行");
                }
                return locked;
            }
        }
    }

    private static LockedNormalization lockNormalization(Connection connection, NormalizationKey key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DevOnlyJsonIdentitySql.LOCK_NORMALIZATION)) {
            bindNormalizationKey(statement, key);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return null;
                }
                LockedNormalization locked = new LockedNormalization(
                        rows.getBytes(1),
                        rows.getBytes(2),
                        rows.getBytes(3),
                        rows.getBytes(4),
                        rows.getString(5),
                        rows.getBytes(6),
                        rows.getString(7),
                        rows.getBytes(8),
                        rows.getBytes(9));
                if (rows.next()) {
                    throw new SQLException("标准化身份锁定了多行");
                }
                return locked;
            }
        }
    }

    private static void bindNormalizationKey(PreparedStatement statement, NormalizationKey key) throws SQLException {
        statement.setBytes(1, key.observation().rawPayloadRef());
        statement.setBytes(2, key.observation().snapshotId());
        statement.setBytes(3, key.observation().contractVersionId());
        statement.setBytes(4, key.observation().fieldPath());
        statement.setString(5, key.normalization().status());
        statement.setBytes(6, key.normalization().version());
        statement.setString(7, key.conversion().status());
        statement.setBytes(8, key.conversion().version());
    }

    private static void setOptional(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private static boolean duplicateKey(SQLException exception) {
        for (SQLException current = exception; current != null; current = current.getNextException()) {
            if (current.getErrorCode() == DevOnlyJsonTaskSql.DUPLICATE_KEY) {
                return true;
            }
        }
        return false;
    }

    private static ObservationKey observationKey(ObservationIdentity identity) {
        return new ObservationKey(
                identity.rawPayloadRef().toBytes(),
                utf8(identity.snapshotId(), SNAPSHOT_ID_MAX_BYTES, true),
                utf8(identity.contractVersionId().value(), CONTRACT_VERSION_ID_MAX_BYTES, true),
                utf8(identity.fieldPath(), FIELD_PATH_MAX_BYTES, true));
    }

    private static RuleColumns normalizationRule(NormalizationRuleVersion version) {
        return switch (version) {
            case NormalizationRuleVersion.Assigned assigned ->
                    new RuleColumns("ASSIGNED", utf8(assigned.versionId(), RULE_VERSION_MAX_BYTES, true));
            case NormalizationRuleVersion.Unassigned ignored -> new RuleColumns("UNASSIGNED", new byte[0]);
        };
    }

    private static RuleColumns conversionRule(ConversionRuleVersion version) {
        return switch (version) {
            case ConversionRuleVersion.Assigned assigned ->
                    new RuleColumns("ASSIGNED", utf8(assigned.versionId(), RULE_VERSION_MAX_BYTES, true));
            case ConversionRuleVersion.Unassigned ignored -> new RuleColumns("UNASSIGNED", new byte[0]);
            case ConversionRuleVersion.NotApplicable ignored -> new RuleColumns("NOT_APPLICABLE", new byte[0]);
        };
    }

    private static byte[] utf8(String value, int maxBytes, boolean limit) {
        CharsetEncoder encoder = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer encoded;
        try {
            encoded = encoder.encode(CharBuffer.wrap(value));
        } catch (CharacterCodingException exception) {
            throw new DevOnlyJsonIdentityEncodingException(false);
        }
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        if (limit && bytes.length > maxBytes) {
            throw new DevOnlyJsonIdentityEncodingException(true);
        }
        return bytes;
    }

    private record ObservationKey(byte[] rawPayloadRef, byte[] snapshotId, byte[] contractVersionId, byte[] fieldPath) {

        private boolean matches(LockedObservation locked) {
            return Arrays.equals(rawPayloadRef, locked.rawPayloadRef())
                    && Arrays.equals(snapshotId, locked.snapshotId())
                    && Arrays.equals(contractVersionId, locked.contractVersionId())
                    && Arrays.equals(fieldPath, locked.fieldPath());
        }
    }

    private record RuleColumns(String status, byte[] version) {
    }

    private record NormalizationKey(ObservationKey observation, RuleColumns normalization, RuleColumns conversion) {

        private boolean matches(LockedNormalization locked) {
            return observation.matches(new LockedObservation(
                    locked.rawPayloadRef(),
                    locked.snapshotId(),
                    locked.contractVersionId(),
                    locked.fieldPath(),
                    "",
                    new byte[0]))
                    && normalization.status().equals(locked.normalizationStatus())
                    && Arrays.equals(normalization.version(), locked.normalizationVersion())
                    && conversion.status().equals(locked.conversionStatus())
                    && Arrays.equals(conversion.version(), locked.conversionVersion());
        }
    }

    private record LockedObservation(
            byte[] rawPayloadRef,
            byte[] snapshotId,
            byte[] contractVersionId,
            byte[] fieldPath,
            String executionStatus,
            byte[] contentDigest) {
    }

    private record LockedNormalization(
            byte[] rawPayloadRef,
            byte[] snapshotId,
            byte[] contractVersionId,
            byte[] fieldPath,
            String normalizationStatus,
            byte[] normalizationVersion,
            String conversionStatus,
            byte[] conversionVersion,
            byte[] contentDigest) {
    }
}
