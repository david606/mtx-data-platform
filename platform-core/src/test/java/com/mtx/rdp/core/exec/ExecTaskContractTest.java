package com.mtx.rdp.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ExecTaskContractTest {

    @Test
    void allowsOnlyTheThreeTransitions() {
        assertTrue(ExecTaskStatus.PENDING.canMoveTo(ExecTaskStatus.RUNNING));
        assertTrue(ExecTaskStatus.RUNNING.canMoveTo(ExecTaskStatus.SUCCEEDED));
        assertTrue(ExecTaskStatus.RUNNING.canMoveTo(ExecTaskStatus.FAILED));
        assertFalse(ExecTaskStatus.PENDING.canMoveTo(ExecTaskStatus.SUCCEEDED));
        assertFalse(ExecTaskStatus.PENDING.canMoveTo(ExecTaskStatus.FAILED));
        assertFalse(ExecTaskStatus.RUNNING.canMoveTo(ExecTaskStatus.PENDING));
        assertFalse(ExecTaskStatus.SUCCEEDED.canMoveTo(ExecTaskStatus.FAILED));
        assertFalse(ExecTaskStatus.FAILED.canMoveTo(ExecTaskStatus.RUNNING));
        assertFalse(ExecTaskStatus.PENDING.canMoveTo(null));
    }

    @Test
    void requestKeyKeepsCaseAndTrailingSpace() {
        RawPayloadRef reference = RawPayloadRef.generate();
        ExecTaskDraft spaced = new ExecTaskDraft("Key-A ", "sync", reference);

        assertEquals("Key-A ", spaced.requestKey());
        assertFalse(ExecTaskIdempotency.sameRequestKey("Key-A", "key-a"));
        assertFalse(ExecTaskIdempotency.sameRequestKey("Key-A", "Key-A "));
        assertTrue(ExecTaskIdempotency.sameRequestKey("Key-A ", "Key-A "));
    }

    @Test
    void sameCreationMatchesOnlyExactTypeAndReference() {
        RawPayloadRef first = RawPayloadRef.generate();
        RawPayloadRef second = RawPayloadRef.generate();

        assertTrue(ExecTaskIdempotency.sameCreation("sync", first, "sync", first));
        assertFalse(ExecTaskIdempotency.sameCreation("sync", first, "replay", first));
        assertFalse(ExecTaskIdempotency.sameCreation("sync", first, "sync", second));
    }

    @Test
    void rejectsRequestKeyBeyondColumnLength() {
        RawPayloadRef reference = RawPayloadRef.generate();
        String tooLong = "k".repeat(ExecTaskDraft.REQUEST_KEY_MAX_CODE_POINTS + 1);

        assertThrows(IllegalArgumentException.class, () -> new ExecTaskDraft(tooLong, "sync", reference));
    }

    @Test
    void completionRejectsForgedPipelineOutcome() {
        RawPayloadRef taskId = RawPayloadRef.generate();
        Instant finishedAt = Instant.parse("2026-11-30T12:00:00Z");

        assertThrows(IllegalArgumentException.class, () -> new ExecCompletion(
                taskId, worker(), ExecTaskStatus.FAILED, "PAYLOAD_READ", "读取失败",
                "NOT_A_REAL_OUTCOME", null, null, finishedAt));
        assertThrows(IllegalArgumentException.class, () -> new ExecCompletion(
                taskId, worker(), ExecTaskStatus.FAILED, "PAYLOAD_DIGEST", "摘要不一致",
                PipelineOutcome.SUCCEEDED.name(), 1, new byte[ExecCompletion.SHA256_LENGTH], finishedAt));
        assertThrows(IllegalArgumentException.class, () -> new ExecCompletion(
                taskId, worker(), ExecTaskStatus.SUCCEEDED, null, null,
                null, 1, new byte[ExecCompletion.SHA256_LENGTH], finishedAt));
    }

    @Test
    void successCompletionKeepsMeasuredDigest() {
        byte[] sha256 = new byte[ExecCompletion.SHA256_LENGTH];
        Arrays.fill(sha256, (byte) 7);
        ExecCompletion completion = new ExecCompletion(
                RawPayloadRef.generate(), worker(), ExecTaskStatus.SUCCEEDED, null, null,
                PipelineOutcome.SUCCEEDED.name(), 4, sha256, Instant.parse("2026-11-30T12:00:00Z"));
        sha256[0] = 9;

        assertEquals(4, completion.payloadLength());
        assertEquals(7, completion.payloadSha256()[0]);
    }

    private static String worker() {
        return "00112233-4455-4677-8899-aabbccddeeff";
    }
}
