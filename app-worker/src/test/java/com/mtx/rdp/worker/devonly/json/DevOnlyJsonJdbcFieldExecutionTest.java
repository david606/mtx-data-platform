package com.mtx.rdp.worker.devonly.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.pipeline.devonly.DevOnlyJsonFieldOutcome;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

class DevOnlyJsonJdbcFieldExecutionTest {

    private final DevOnlyJsonJdbcFieldExecution execution = new DevOnlyJsonJdbcFieldExecution();

    @Test
    void mappedFieldRegistersObservationAndNormalizationInOneCommit() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(DevOnlyJsonJdbcFakeJdbc.runningStore(script), "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded succeeded =
                assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded.class, result);
        DevOnlyJsonFieldOutcome.Registered registered =
                assertInstanceOf(DevOnlyJsonFieldOutcome.Registered.class, succeeded.outcome());
        assertInstanceOf(ObservationRegisterResult.Accepted.class, registered.observation());
        assertInstanceOf(NormalizationRegisterResult.Accepted.class, registered.normalization().orElseThrow());
        assertEquals(1, script.observations.size());
        assertEquals(1, script.normalizations.size());
        assertEquals(3, script.commits);
        assertTrue(script.sql.stream().anyMatch(DevOnlyJsonJdbcSqlProbe::insertObservation));
        assertTrue(script.sql.stream().anyMatch(DevOnlyJsonJdbcSqlProbe::insertNormalization));
        assertTrue(script.sql.stream().anyMatch(DevOnlyJsonJdbcSqlProbe::completeTask));
    }

    @Test
    void unmappedFieldOnlyRegistersObservation() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        script.fieldPath = "unknown";
        script.payload = "{\"item\":\"tea\"}".getBytes();
        script.mappings = List.of(DevOnlyJsonJdbcFakeJdbc.mapping("item", true));

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(DevOnlyJsonJdbcFakeJdbc.runningStore(script), "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded succeeded =
                assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded.class, result);
        DevOnlyJsonFieldOutcome.Registered registered =
                assertInstanceOf(DevOnlyJsonFieldOutcome.Registered.class, succeeded.outcome());
        assertTrue(registered.normalization().isEmpty());
        assertEquals(1, script.observations.size());
        assertEquals(0, script.normalizations.size());
    }

    @Test
    void observationConflictSkipsNormalizationForMappedField() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        var store = DevOnlyJsonJdbcFakeJdbc.runningStore(script);
        execution.execute(store, "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        script.taskId = "task-2";
        script.payload = "{\"item\":\"coffee\"}".getBytes();
        int normalizationInserts = countNormalizationInserts(script);
        script.pendingTaskId = "task-2";
        store.submit(DevOnlyJsonJdbcFakeJdbc.draft(script), DevOnlyJsonJdbcFakeJdbc.publishedSnapshot(script), DevOnlyJsonJdbcFakeJdbc.MOMENT);
        store.claim(script.workerId, DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(store, "task-2", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded succeeded =
                assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded.class, result);
        DevOnlyJsonFieldOutcome.Registered registered =
                assertInstanceOf(DevOnlyJsonFieldOutcome.Registered.class, succeeded.outcome());
        assertInstanceOf(ObservationRegisterResult.Conflict.class, registered.observation());
        assertTrue(registered.normalization().isEmpty());
        assertEquals(normalizationInserts, countNormalizationInserts(script));
    }

    @Test
    void differentFieldIdentitiesDoNotInterfere() {
        DevOnlyJsonJdbcFakeJdbc.Script itemScript = new DevOnlyJsonJdbcFakeJdbc.Script();
        execution.execute(DevOnlyJsonJdbcFakeJdbc.runningStore(itemScript), "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFakeJdbc.Script amountScript = new DevOnlyJsonJdbcFakeJdbc.Script();
        amountScript.taskId = "task-2";
        amountScript.fieldPath = "amount";
        amountScript.payload = "{\"amount\":1}".getBytes();
        amountScript.mappings = List.of(DevOnlyJsonJdbcFakeJdbc.mapping("amount", true));

        execution.execute(DevOnlyJsonJdbcFakeJdbc.runningStore(amountScript), "task-2", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        assertEquals(1, itemScript.observations.size());
        assertEquals(1, amountScript.observations.size());
        assertEquals(1, itemScript.normalizations.size());
        assertEquals(1, amountScript.normalizations.size());
    }

    @Test
    void sameFieldRetryUsesExistingSemantics() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        var store = DevOnlyJsonJdbcFakeJdbc.runningStore(script);
        execution.execute(store, "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        script.taskId = "task-2";
        script.pendingTaskId = "task-2";
        store.submit(DevOnlyJsonJdbcFakeJdbc.draft(script), DevOnlyJsonJdbcFakeJdbc.publishedSnapshot(script), DevOnlyJsonJdbcFakeJdbc.MOMENT);
        store.claim(script.workerId, DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(store, "task-2", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonFieldOutcome.Registered registered = assertInstanceOf(
                DevOnlyJsonFieldOutcome.Registered.class,
                assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.Succeeded.class, result).outcome());
        assertInstanceOf(ObservationRegisterResult.Existing.class, registered.observation());
        assertInstanceOf(NormalizationRegisterResult.Existing.class, registered.normalization().orElseThrow());
        assertEquals(1, script.observations.size());
        assertEquals(1, script.normalizations.size());
    }

    @Test
    void observationAndCompleteShareSingleExecutionCommit() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        var store = DevOnlyJsonJdbcFakeJdbc.runningStore(script);
        int commitsBeforeExecute = script.commits;

        execution.execute(store, "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        assertEquals(commitsBeforeExecute + 1, script.commits);
        assertEquals(0, script.rollbacks);
    }

    @Test
    void normalizationFailureRollsBackObservationBeforeRetry() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        script.failNormalizationInsert = true;

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(DevOnlyJsonJdbcFakeJdbc.runningStore(script), "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.PersistenceFailure.class, result);
        assertEquals(0, script.observations.size());
        assertTrue(script.rollbacks >= 1);
        assertTrue(script.sql.stream().anyMatch(DevOnlyJsonJdbcSqlProbe::failTask));
    }

    @Test
    void completeCommitUnknownDoesNotAutoRetry() {
        DevOnlyJsonJdbcFakeJdbc.Script script = new DevOnlyJsonJdbcFakeJdbc.Script();
        script.commitFailure = new SQLException("commit failed");
        script.failCommitAt = 2;
        var store = DevOnlyJsonJdbcFakeJdbc.runningStore(script);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult result =
                execution.execute(store, "task-1", "worker-1", DevOnlyJsonJdbcFakeJdbc.MOMENT);

        DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.PersistenceFailure failure =
                assertInstanceOf(DevOnlyJsonJdbcFieldExecution.DevOnlyJsonJdbcExecuteResult.PersistenceFailure.class, result);
        assertTrue(failure.commitUnknown());
        assertEquals(1, script.observations.size());
        assertEquals(2, script.commits);
    }

    @Test
    void completionMappingMarksRegisteredExtraction() {
        DevOnlyJsonFieldOutcome.Rejected rejected = new DevOnlyJsonFieldOutcome.Rejected("bad-json");
        var completion = DevOnlyJsonJdbcFieldExecution.completionFromOutcome(rejected, DevOnlyJsonJdbcFakeJdbc.MOMENT);
        assertEquals(java.util.Optional.of("REJECTED"), completion.extractionStatus());
        assertEquals(java.util.Optional.of("bad-json"), completion.rejectionReason());
    }

    private static int countNormalizationInserts(DevOnlyJsonJdbcFakeJdbc.Script script) {
        return (int) script.sql.stream().filter(DevOnlyJsonJdbcSqlProbe::insertNormalization).count();
    }
}