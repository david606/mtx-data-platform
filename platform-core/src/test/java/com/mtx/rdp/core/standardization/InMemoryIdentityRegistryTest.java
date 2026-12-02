package com.mtx.rdp.core.standardization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class InMemoryIdentityRegistryTest {

    private static final RawPayloadRef RAW_REF =
            RawPayloadRef.parse("00112233-4455-4677-8899-aabbccddeeff");

    private static final Instant OBSERVED_AT = Instant.parse("2026-12-02T00:00:00Z");

    private static final ContentDigest DIGEST_A = new ContentDigest(new byte[] {1, 2, 3});

    private static final ContentDigest DIGEST_B = new ContentDigest(new byte[] {9, 9, 9});

    private static final int CONCURRENT_THREADS = 16;

    @Test
    void firstObservationRegisterIsAccepted() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");

        ObservationRegisterResult result = registry.registerObservation(fact);

        ObservationRegisterResult.Accepted accepted =
                assertInstanceOf(ObservationRegisterResult.Accepted.class, result);
        assertSame(fact, accepted.registered());
        assertSame(fact, registry.findObservation(fact.observationIdentity()).orElseThrow());
    }

    @Test
    void sameObservationIdentityAndDigestReusesExisting() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact first = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        FieldFact retry = mappedFact(identity("/orderAmount"), DIGEST_A, "task-2");

        registry.registerObservation(first);
        ObservationRegisterResult result = registry.registerObservation(retry);

        ObservationRegisterResult.Existing existing =
                assertInstanceOf(ObservationRegisterResult.Existing.class, result);
        assertSame(first, existing.registered());
        assertEquals("task-1", existing.registered().taskId());
        assertSame(first, registry.findObservation(first.observationIdentity()).orElseThrow());
    }

    @Test
    void sameObservationIdentityDifferentDigestIsConflictAndDoesNotOverwrite() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact first = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        FieldFact conflicting = mappedFact(identity("/orderAmount"), DIGEST_B, "task-2");

        registry.registerObservation(first);
        ObservationRegisterResult result = registry.registerObservation(conflicting);

        ObservationRegisterResult.Conflict conflict =
                assertInstanceOf(ObservationRegisterResult.Conflict.class, result);
        assertSame(first, conflict.registered());
        assertEquals(DIGEST_A, registry.findObservation(first.observationIdentity()).orElseThrow().contentDigest());
        assertNotEquals(DIGEST_B, conflict.registered().contentDigest());
    }

    @Test
    void sameObservationIdentityDifferentStatusIsConflict() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact mapped = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        FieldFact unmapped = unmappedFact(identity("/orderAmount"), DIGEST_A, "task-2");

        registry.registerObservation(mapped);
        ObservationRegisterResult result = registry.registerObservation(unmapped);

        assertInstanceOf(ObservationRegisterResult.Conflict.class, result);
        assertEquals(
                FieldExecutionStatus.MAPPED,
                registry.findObservation(mapped.observationIdentity()).orElseThrow().executionStatus());
    }

    @Test
    void differentObservationIdentitiesRegisterIndependently() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact orderAmount = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        FieldFact payAmount = mappedFact(identity("/payAmount"), DIGEST_B, "task-1");

        assertInstanceOf(
                ObservationRegisterResult.Accepted.class, registry.registerObservation(orderAmount));
        assertInstanceOf(
                ObservationRegisterResult.Accepted.class, registry.registerObservation(payAmount));
        assertSame(orderAmount, registry.findObservation(orderAmount.observationIdentity()).orElseThrow());
        assertSame(payAmount, registry.findObservation(payAmount.observationIdentity()).orElseThrow());
    }

    @Test
    void concurrentSameObservationIdentityAndDigestYieldsOneWinner() throws Exception {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        List<ObservationRegisterResult> results = runConcurrently(CONCURRENT_THREADS, index ->
                registry.registerObservation(mappedFact(observation, DIGEST_A, "task-" + index)));

        int accepted = 0;
        int existing = 0;
        FieldFact winner = null;
        for (ObservationRegisterResult result : results) {
            switch (result) {
                case ObservationRegisterResult.Accepted acceptedResult -> {
                    accepted++;
                    winner = acceptedResult.registered();
                }
                case ObservationRegisterResult.Existing existingResult -> {
                    existing++;
                    if (winner == null) {
                        winner = existingResult.registered();
                    } else {
                        assertSame(winner, existingResult.registered());
                    }
                }
                case ObservationRegisterResult.Conflict conflict ->
                        throw new AssertionError("相同摘要不应冲突: " + conflict);
            }
        }
        assertEquals(1, accepted);
        assertEquals(CONCURRENT_THREADS - 1, existing);
        FieldFact stored = registry.findObservation(observation).orElseThrow();
        assertSame(winner, stored);
        assertEquals(DIGEST_A, stored.contentDigest());
        assertEquals(FieldExecutionStatus.MAPPED, stored.executionStatus());
        for (ObservationRegisterResult result : results) {
            assertSame(stored, result.registered());
        }
    }

    @Test
    void concurrentSameObservationIdentityDifferentDigestKeepsSingleWinner() throws Exception {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        List<ObservationRegisterResult> results = runConcurrently(CONCURRENT_THREADS, index -> {
            ContentDigest digest = new ContentDigest(new byte[] {(byte) (index + 1), 7, 8});
            return registry.registerObservation(mappedFact(observation, digest, "task-" + index));
        });

        int accepted = 0;
        int conflict = 0;
        FieldFact winner = null;
        for (ObservationRegisterResult result : results) {
            switch (result) {
                case ObservationRegisterResult.Accepted acceptedResult -> {
                    accepted++;
                    winner = acceptedResult.registered();
                }
                case ObservationRegisterResult.Conflict conflictResult -> {
                    conflict++;
                    if (winner == null) {
                        winner = conflictResult.registered();
                    } else {
                        assertSame(winner, conflictResult.registered());
                    }
                }
                case ObservationRegisterResult.Existing existing ->
                        throw new AssertionError("不同摘要不应复用: " + existing);
            }
        }
        assertEquals(1, accepted);
        assertEquals(CONCURRENT_THREADS - 1, conflict);
        FieldFact stored = registry.findObservation(observation).orElseThrow();
        assertSame(winner, stored);
        assertEquals(stored.taskId(), winner.taskId());
        assertEquals(stored.contentDigest(), winner.contentDigest());
        for (ObservationRegisterResult result : results) {
            assertSame(stored, result.registered());
        }
    }

    @Test
    void invalidObservationDoesNotLeaveARegistrationAndCanRetry() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");

        assertThrows(IllegalArgumentException.class, () -> registry.registerObservation(null));
        assertEquals(Optional.empty(), registry.findObservation(observation));

        FieldFact fact = mappedFact(observation, DIGEST_A, "task-1");
        assertInstanceOf(ObservationRegisterResult.Accepted.class, registry.registerObservation(fact));
        assertSame(fact, registry.findObservation(observation).orElseThrow());
    }

    @Test
    void laterRequestsCannotOverwriteARegisteredObservation() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact first = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        registry.registerObservation(first);

        registry.registerObservation(mappedFact(identity("/orderAmount"), DIGEST_A, "task-2"));
        registry.registerObservation(mappedFact(identity("/orderAmount"), DIGEST_B, "task-3"));

        FieldFact stored = registry.findObservation(first.observationIdentity()).orElseThrow();
        assertSame(first, stored);
        assertEquals("task-1", stored.taskId());
        assertEquals(DIGEST_A, stored.contentDigest());
    }

    @Test
    void mappedObservationAcceptsNormalizationAndSameDigestReusesIt() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        NormalizationIdentity identity = normalization(fact.observationIdentity());
        registry.registerObservation(fact);

        NormalizationRegisterResult first = registry.registerNormalization(identity, DIGEST_A);
        NormalizationRegisterResult retry = registry.registerNormalization(identity, DIGEST_A);

        NormalizationRegisterResult.Accepted accepted =
                assertInstanceOf(NormalizationRegisterResult.Accepted.class, first);
        NormalizationRegisterResult.Existing existing =
                assertInstanceOf(NormalizationRegisterResult.Existing.class, retry);
        assertSame(accepted.registered(), existing.registered());
        assertSame(accepted.registered(), registry.findNormalization(identity).orElseThrow());
    }

    @Test
    void sameNormalizationIdentityDifferentDigestIsConflict() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        NormalizationIdentity identity = normalization(fact.observationIdentity());
        registry.registerObservation(fact);
        registry.registerNormalization(identity, DIGEST_A);

        NormalizationRegisterResult result = registry.registerNormalization(identity, DIGEST_B);

        NormalizationRegisterResult.Conflict conflict =
                assertInstanceOf(NormalizationRegisterResult.Conflict.class, result);
        assertEquals(DIGEST_A, conflict.registered().contentDigest());
        assertEquals(DIGEST_A, registry.findNormalization(identity).orElseThrow().contentDigest());
    }

    @Test
    void differentNormalizationIdentitiesRegisterIndependently() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        registry.registerObservation(fact);
        NormalizationIdentity first = new NormalizationIdentity(
                fact.observationIdentity(),
                NormalizationRuleVersion.assigned("nr-1"),
                ConversionRuleVersion.unassigned());
        NormalizationIdentity second = new NormalizationIdentity(
                fact.observationIdentity(),
                NormalizationRuleVersion.assigned("nr-2"),
                ConversionRuleVersion.notApplicable());

        assertInstanceOf(
                NormalizationRegisterResult.Accepted.class,
                registry.registerNormalization(first, DIGEST_A));
        assertInstanceOf(
                NormalizationRegisterResult.Accepted.class,
                registry.registerNormalization(second, DIGEST_B));
        assertEquals(DIGEST_A, registry.findNormalization(first).orElseThrow().contentDigest());
        assertEquals(DIGEST_B, registry.findNormalization(second).orElseThrow().contentDigest());
    }

    @Test
    void unmappedAndConflictObservationsDoNotCreateNormalizationIdentity() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact unmapped = unmappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        FieldFact conflict = conflictFact(identity("/payAmount"), DIGEST_A, "task-1");
        registry.registerObservation(unmapped);
        registry.registerObservation(conflict);

        NormalizationRegisterResult unmappedRejected =
                registry.registerNormalization(normalization(unmapped.observationIdentity()), DIGEST_A);
        NormalizationRegisterResult conflictRejected =
                registry.registerNormalization(normalization(conflict.observationIdentity()), DIGEST_A);

        assertEquals(
                "UNMAPPED 与 CONFLICT 不产生标准化身份",
                assertInstanceOf(NormalizationRegisterResult.Rejected.class, unmappedRejected).detail());
        assertEquals(
                "UNMAPPED 与 CONFLICT 不产生标准化身份",
                assertInstanceOf(NormalizationRegisterResult.Rejected.class, conflictRejected).detail());
        assertEquals(Optional.empty(), registry.findNormalization(normalization(unmapped.observationIdentity())));
        assertEquals(Optional.empty(), registry.findNormalization(normalization(conflict.observationIdentity())));
        assertSame(unmapped, registry.findObservation(unmapped.observationIdentity()).orElseThrow());
        assertSame(conflict, registry.findObservation(conflict.observationIdentity()).orElseThrow());
    }

    @Test
    void missingObservationRejectsNormalizationAndRetrySucceedsAfterMappedRegister() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        ObservationIdentity observation = identity("/orderAmount");
        NormalizationIdentity identity = normalization(observation);

        NormalizationRegisterResult missing = registry.registerNormalization(identity, DIGEST_A);
        assertEquals(
                "标准化身份缺少已登记的字段事实",
                assertInstanceOf(NormalizationRegisterResult.Rejected.class, missing).detail());
        assertEquals(Optional.empty(), registry.findNormalization(identity));

        FieldFact fact = mappedFact(observation, DIGEST_A, "task-1");
        assertInstanceOf(ObservationRegisterResult.Accepted.class, registry.registerObservation(fact));
        assertInstanceOf(
                NormalizationRegisterResult.Accepted.class, registry.registerNormalization(identity, DIGEST_A));
        assertEquals(DIGEST_A, registry.findNormalization(identity).orElseThrow().contentDigest());
    }

    @Test
    void concurrentSameNormalizationIdentityAndDigestYieldsOneWinner() throws Exception {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        NormalizationIdentity identity = normalization(fact.observationIdentity());
        registry.registerObservation(fact);

        List<NormalizationRegisterResult> results = runConcurrently(
                CONCURRENT_THREADS, index -> registry.registerNormalization(identity, DIGEST_A));

        int accepted = 0;
        int existing = 0;
        NormalizationRegistration winner = null;
        for (NormalizationRegisterResult result : results) {
            switch (result) {
                case NormalizationRegisterResult.Accepted acceptedResult -> {
                    accepted++;
                    winner = acceptedResult.registered();
                }
                case NormalizationRegisterResult.Existing existingResult -> {
                    existing++;
                    if (winner == null) {
                        winner = existingResult.registered();
                    } else {
                        assertSame(winner, existingResult.registered());
                    }
                }
                case NormalizationRegisterResult.Conflict conflict ->
                        throw new AssertionError("相同摘要不应冲突: " + conflict);
                case NormalizationRegisterResult.Rejected rejected ->
                        throw new AssertionError("MAPPED 观察不应拒绝标准化登记: " + rejected);
            }
        }
        assertEquals(1, accepted);
        assertEquals(CONCURRENT_THREADS - 1, existing);
        NormalizationRegistration stored = registry.findNormalization(identity).orElseThrow();
        assertSame(winner, stored);
        assertEquals(DIGEST_A, winner.contentDigest());
        for (NormalizationRegisterResult result : results) {
            switch (result) {
                case NormalizationRegisterResult.Accepted acceptedResult ->
                        assertSame(stored, acceptedResult.registered());
                case NormalizationRegisterResult.Existing existingResult ->
                        assertSame(stored, existingResult.registered());
                default -> throw new AssertionError("未预期结果: " + result);
            }
        }
    }

    @Test
    void concurrentSameNormalizationIdentityDifferentDigestKeepsSingleWinner() throws Exception {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        NormalizationIdentity identity = normalization(fact.observationIdentity());
        registry.registerObservation(fact);

        List<NormalizationRegisterResult> results = runConcurrently(CONCURRENT_THREADS, index -> {
            ContentDigest digest = new ContentDigest(new byte[] {(byte) (index + 1), 4, 5});
            return registry.registerNormalization(identity, digest);
        });

        int accepted = 0;
        int conflict = 0;
        NormalizationRegistration winner = null;
        for (NormalizationRegisterResult result : results) {
            switch (result) {
                case NormalizationRegisterResult.Accepted acceptedResult -> {
                    accepted++;
                    winner = acceptedResult.registered();
                }
                case NormalizationRegisterResult.Conflict conflictResult -> {
                    conflict++;
                    if (winner == null) {
                        winner = conflictResult.registered();
                    } else {
                        assertSame(winner, conflictResult.registered());
                    }
                }
                case NormalizationRegisterResult.Existing existing ->
                        throw new AssertionError("不同摘要不应复用: " + existing);
                case NormalizationRegisterResult.Rejected rejected ->
                        throw new AssertionError("MAPPED 观察不应拒绝标准化登记: " + rejected);
            }
        }
        assertEquals(1, accepted);
        assertEquals(CONCURRENT_THREADS - 1, conflict);
        NormalizationRegistration stored = registry.findNormalization(identity).orElseThrow();
        assertSame(winner, stored);
        assertEquals(stored.contentDigest(), winner.contentDigest());
        for (NormalizationRegisterResult result : results) {
            switch (result) {
                case NormalizationRegisterResult.Accepted acceptedResult ->
                        assertSame(stored, acceptedResult.registered());
                case NormalizationRegisterResult.Conflict conflictResult ->
                        assertSame(stored, conflictResult.registered());
                default -> throw new AssertionError("未预期结果: " + result);
            }
        }
    }

    @Test
    void invalidNormalizationInputDoesNotChangeExistingRegistration() {
        InMemoryIdentityRegistry registry = new InMemoryIdentityRegistry();
        FieldFact fact = mappedFact(identity("/orderAmount"), DIGEST_A, "task-1");
        NormalizationIdentity identity = normalization(fact.observationIdentity());
        registry.registerObservation(fact);
        registry.registerNormalization(identity, DIGEST_A);

        assertThrows(IllegalArgumentException.class, () -> registry.registerNormalization(null, DIGEST_A));
        assertThrows(IllegalArgumentException.class, () -> registry.registerNormalization(identity, null));
        assertEquals(DIGEST_A, registry.findNormalization(identity).orElseThrow().contentDigest());
        assertSame(fact, registry.findObservation(fact.observationIdentity()).orElseThrow());
    }

    private static ObservationIdentity identity(String fieldPath) {
        return new ObservationIdentity(
                RAW_REF, "snap-1", InternalContractVersionId.of("cv-1"), fieldPath);
    }

    private static NormalizationIdentity normalization(ObservationIdentity observation) {
        return new NormalizationIdentity(
                observation, NormalizationRuleVersion.unassigned(), ConversionRuleVersion.unassigned());
    }

    private static FieldFact mappedFact(ObservationIdentity identity, ContentDigest digest, String taskId) {
        return new FieldFact(
                identity,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.MAPPED,
                Optional.of("mv-1"),
                Optional.empty(),
                Optional.of("AMT.ORD.ORIGINAL"),
                digest,
                taskId,
                OBSERVED_AT);
    }

    private static FieldFact unmappedFact(ObservationIdentity identity, ContentDigest digest, String taskId) {
        return new FieldFact(
                identity,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.UNMAPPED,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                digest,
                taskId,
                OBSERVED_AT);
    }

    private static FieldFact conflictFact(ObservationIdentity identity, ContentDigest digest, String taskId) {
        return new FieldFact(
                identity,
                Optional.of("88.50"),
                Presence.NUMERIC_TEXT,
                FieldExecutionStatus.CONFLICT,
                Optional.empty(),
                Optional.of("cd-1"),
                Optional.empty(),
                digest,
                taskId,
                OBSERVED_AT);
    }

    private static <T> List<T> runConcurrently(int threads, ConcurrentCall<T> call) throws Exception {
        CyclicBarrier start = new CyclicBarrier(threads);
        AtomicInteger threadIndex = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName("identity-registry-test-" + threadIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Callable<T>> tasks = new ArrayList<>(threads);
            for (int index = 0; index < threads; index++) {
                int current = index;
                tasks.add(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return call.run(current);
                });
            }
            List<Future<T>> futures = pool.invokeAll(tasks, 10, TimeUnit.SECONDS);
            List<T> results = new ArrayList<>(threads);
            for (Future<T> future : futures) {
                results.add(future.get(1, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface ConcurrentCall<T> {

        T run(int index) throws Exception;
    }
}
