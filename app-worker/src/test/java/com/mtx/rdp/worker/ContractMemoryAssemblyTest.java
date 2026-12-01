package com.mtx.rdp.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ContractSnapshot;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.pipeline.ContractMemoryPass;
import com.mtx.rdp.pipeline.ContractMemoryResult;
import com.mtx.rdp.quality.structure.RequiredStructureCheck;
import com.mtx.rdp.transform.structure.Utf8ContractTransform;
import com.mtx.rdp.writer.memory.InMemoryRecordWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContractMemoryAssemblyTest {

    @Test
    void workerAssemblesMemoryContractPassWithoutExternalInfrastructure() {
        InMemoryRecordWriter writer = new InMemoryRecordWriter();
        ContractMemoryPass pass = new ContractMemoryPass(
                new Utf8ContractTransform(), new RequiredStructureCheck(), writer);
        byte[] raw = "order=1".getBytes(StandardCharsets.UTF_8);
        ContractMemoryResult result = pass.execute(
                () -> snapshot("snapshot-1", "cv-1"),
                ExternalContractVersion.declared("1.0"),
                raw,
                "store-a");

        assertEquals(PipelineOutcome.SUCCEEDED, result.outcome());
        assertEquals("cv-1", result.contractVersionId());
        assertEquals(1, writer.stored().size());
        assertEquals("order=1", writer.stored().getFirst().structuredText());
        assertEquals("store-a", writer.stored().getFirst().sourceName());
        assertEquals(result.executionId(), writer.stored().getFirst().executionId());
        assertArrayEquals(raw, writer.stored().getFirst().rawPayload());
    }

    @Test
    void assembledQualityRejectionDoesNotStoreMemoryRecord() {
        InMemoryRecordWriter writer = new InMemoryRecordWriter();
        ContractMemoryPass pass = new ContractMemoryPass(
                new Utf8ContractTransform(), new RequiredStructureCheck(), writer);
        ContractMemoryResult result = pass.execute(
                () -> snapshot("snapshot-1", "cv-1"),
                ExternalContractVersion.declared("1.0"),
                "hello".getBytes(StandardCharsets.UTF_8),
                "store-a");

        assertEquals(PipelineOutcome.QUALITY_REJECTED, result.outcome());
        assertEquals(0, writer.stored().size());
    }

    private static ContractSnapshot snapshot(String snapshotId, String contractVersionId) {
        ContractFamilyId family = ContractFamilyId.of("family-a");
        ExternalContractVersion version = ExternalContractVersion.declared("1.0");
        return new ContractSnapshot(snapshotId, family, List.of(
                new SnapshotContractVersionEntry(snapshotId, contractVersionId, family, version)));
    }
}
