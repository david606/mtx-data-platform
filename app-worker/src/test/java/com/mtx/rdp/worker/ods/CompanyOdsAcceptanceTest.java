package com.mtx.rdp.worker.ods;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.ods.OdsIngestionStatus;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.DorisState;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.IndexView;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.MysqlView;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.Observation;
import com.mtx.rdp.worker.ods.CompanyOdsAcceptance.ResultView;
import com.mtx.rdp.writer.ods.OdsIngestionResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class CompanyOdsAcceptanceTest {

    @Test
    void firstSecondAndLaterRunsUseDistinctTopics() {
        List<String> runIds = new ArrayList<>();
        Set<String> topics = new HashSet<>();
        for (int count = 0; count < 5; count++) {
            String runId = CompanyOdsAcceptance.newRunId();
            runIds.add(runId);
            topics.add(CompanyOdsAcceptance.topic(runId));
            assertEquals("", CompanyOdsAcceptance.explain(passing(runId)));
        }
        assertEquals(5, new HashSet<>(runIds).size());
        assertEquals(5, topics.size());
        assertTrue(topics.iterator().next().startsWith(CompanyOdsAcceptance.TOPIC_PREFIX));
    }

    @Test
    void historicalMessageCannotSatisfyTheCurrentRun() {
        String current = CompanyOdsAcceptance.newRunId();
        String historical = CompanyOdsAcceptance.newRunId();
        Observation mixed = passing(current);
        List<ResultView> initial = List.of(
                result(OdsIngestionResult.Kind.INDEXED, CompanyOdsAcceptance.ingestionId(historical), true),
                result(OdsIngestionResult.Kind.INDEXED, CompanyOdsAcceptance.ingestionId(current), true));
        assertEquals("unexpected-message", CompanyOdsAcceptance.explain(replaceInitial(mixed, initial)));
        assertEquals("unexpected-message", CompanyOdsAcceptance.explain(replaceInitial(mixed, List.of(
                result(OdsIngestionResult.Kind.INDEXED, CompanyOdsAcceptance.ingestionId(historical), true)))));
        assertNotEquals(CompanyOdsAcceptance.topic(current), CompanyOdsAcceptance.topic(historical));
    }

    @Test
    void missingCurrentMessageFails() {
        String runId = CompanyOdsAcceptance.newRunId();
        assertEquals("not-consumed", CompanyOdsAcceptance.explain(replaceInitial(passing(runId), List.of())));
        assertEquals("not-produced", CompanyOdsAcceptance.explain(new Observation(
                runId, false, List.of(), List.of(), List.of(), null, DorisState.EMPTY, null, 0)));
    }

    @Test
    void redeliveryAndMetadataConflictKeepTheOriginalBody() {
        String runId = CompanyOdsAcceptance.newRunId();
        Observation passing = passing(runId);
        assertEquals("", CompanyOdsAcceptance.explain(passing));
        String expectedId = CompanyOdsAcceptance.ingestionId(runId);
        assertEquals("replay-mismatch", CompanyOdsAcceptance.explain(new Observation(
                runId,
                true,
                passing.initial(),
                passing.conflict(),
                List.of(
                        result(OdsIngestionResult.Kind.INDEXED, expectedId, true),
                        result(OdsIngestionResult.Kind.CONFLICT, expectedId, false)),
                passing.mysql(),
                passing.dorisState(),
                passing.dorisRow(),
                0)));
        assertEquals("conflict-mismatch", CompanyOdsAcceptance.explain(new Observation(
                runId,
                true,
                passing.initial(),
                List.of(result(OdsIngestionResult.Kind.INDEXED, expectedId, true)),
                passing.replay(),
                passing.mysql(),
                passing.dorisState(),
                passing.dorisRow(),
                0)));
        MysqlView overwritten = mysql(runId, "store-ods-conflict");
        assertEquals("mysql-body", CompanyOdsAcceptance.explain(new Observation(
                runId,
                true,
                passing.initial(),
                passing.conflict(),
                passing.replay(),
                overwritten,
                DorisState.ONE,
                index(overwritten),
                0)));
    }

    @Test
    void dorisPermissionEmptyDuplicateAndMysqlFailureDoNotPass() {
        String runId = CompanyOdsAcceptance.newRunId();
        Observation passing = passing(runId);
        assertEquals("doris-permission", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                passing.mysql(), DorisState.PERMISSION_DENIED, null, 0)));
        assertEquals("doris-empty", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                passing.mysql(), DorisState.EMPTY, null, 0)));
        assertEquals("doris-duplicate", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                passing.mysql(), DorisState.DUPLICATE, passing.dorisRow(), 0)));
        assertEquals("doris-failed", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                passing.mysql(), DorisState.FAILED, null, 0)));
        assertEquals("mysql-failed", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                failedMysql(), DorisState.ONE, passing.dorisRow(), 0)));
        assertEquals("mysql-count", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                new MysqlView(false, true, 2, passing.mysql().ingestionId(), passing.mysql().sourceSystem(),
                        passing.mysql().sourceMessageId(), passing.mysql().sourceEventId(), passing.mysql().storeId(),
                        passing.mysql().messageType(), passing.mysql().receivedAtEpochMilli(),
                        passing.mysql().payloadFormat(), passing.mysql().payloadText(),
                        passing.mysql().payloadByteLength(), passing.mysql().payloadSha256(),
                        passing.mysql().rawPayloadReference(), passing.mysql().status()),
                DorisState.ONE, passing.dorisRow(), 0)));
    }

    @Test
    void committedOffsetFailsTheRun() {
        String runId = CompanyOdsAcceptance.newRunId();
        Observation passing = passing(runId);
        assertEquals("offset-committed", CompanyOdsAcceptance.explain(new Observation(
                runId, true, passing.initial(), passing.conflict(), passing.replay(),
                passing.mysql(), passing.dorisState(), passing.dorisRow(), 1)));
    }

    private static Observation replaceInitial(Observation observation, List<ResultView> initial) {
        return new Observation(
                observation.runId(),
                observation.produced(),
                initial,
                observation.conflict(),
                observation.replay(),
                observation.mysql(),
                observation.dorisState(),
                observation.dorisRow(),
                observation.committedOffsets());
    }

    private static Observation passing(String runId) {
        String ingestionId = CompanyOdsAcceptance.ingestionId(runId);
        MysqlView mysql = mysql(runId, CompanyOdsAcceptance.STORE_ID);
        return new Observation(
                runId,
                true,
                List.of(result(OdsIngestionResult.Kind.INDEXED, ingestionId, true)),
                List.of(result(OdsIngestionResult.Kind.CONFLICT, ingestionId, false)),
                List.of(
                        result(OdsIngestionResult.Kind.ALREADY_INDEXED, ingestionId, false),
                        result(OdsIngestionResult.Kind.CONFLICT, ingestionId, false)),
                mysql,
                DorisState.ONE,
                index(mysql),
                0);
    }

    private static ResultView result(OdsIngestionResult.Kind kind, String ingestionId, boolean dorisCalled) {
        return new ResultView(kind, ingestionId, dorisCalled);
    }

    private static MysqlView mysql(String runId, String storeId) {
        String marker = CompanyOdsAcceptance.marker(runId);
        byte[] body = marker.getBytes(StandardCharsets.UTF_8);
        String ingestionId = CompanyOdsAcceptance.ingestionId(runId);
        return new MysqlView(
                false,
                true,
                1,
                ingestionId,
                CompanyOdsAcceptance.SOURCE_SYSTEM,
                CompanyOdsAcceptance.messageId(runId),
                CompanyOdsAcceptance.EVENT_ID,
                storeId,
                CompanyOdsAcceptance.MESSAGE_TYPE,
                1_700_000_000_000L,
                CompanyOdsAcceptance.PAYLOAD_FORMAT,
                marker,
                body.length,
                sha256(body),
                "ods-raw:" + ingestionId,
                OdsIngestionStatus.INDEXED);
    }

    private static IndexView index(MysqlView mysql) {
        return new IndexView(
                mysql.ingestionId(),
                mysql.sourceSystem(),
                mysql.sourceMessageId(),
                mysql.sourceEventId(),
                mysql.storeId(),
                mysql.messageType(),
                mysql.receivedAtEpochMilli(),
                mysql.payloadFormat(),
                mysql.payloadByteLength(),
                mysql.payloadSha256(),
                mysql.rawPayloadReference(),
                mysql.status().name());
    }

    private static MysqlView failedMysql() {
        return new MysqlView(true, false, 0, "", "", "", "", "", "", 0L, "", "", 0, "", "", null);
    }

    private static String sha256(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            StringBuilder text = new StringBuilder(digest.length * 2);
            for (byte item : digest) {
                text.append(Character.forDigit((item >> 4) & 0xf, 16));
                text.append(Character.forDigit(item & 0xf, 16));
            }
            return text.toString();
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
