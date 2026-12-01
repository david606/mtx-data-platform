package com.mtx.rdp.pipeline;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.mtx.rdp.core.contract.ContractFamilyId;
import com.mtx.rdp.core.contract.ContractSnapshot;
import com.mtx.rdp.core.contract.ContractSnapshotReader;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.SnapshotContractVersionEntry;
import com.mtx.rdp.core.pipeline.ContractTransform;
import com.mtx.rdp.core.pipeline.ContractTransformInput;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContractMemoryPassTest {

    private static final ContractFamilyId FAMILY = ContractFamilyId.of("family-a");

    private static final ExternalContractVersion VERSION = ExternalContractVersion.declared("1.0");

    private static final ExternalContractVersion OTHER_VERSION = ExternalContractVersion.declared("2.0");

    @Test
    void successRunsResolvedStagesOnceInOrder() {
        Stages stages = new Stages();
        byte[] raw = bytes("order=1");
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), VERSION, raw, "store-a");

        assertEquals(PipelineOutcome.SUCCEEDED, result.outcome());
        assertEquals("memory:" + result.executionId(), result.detail());
        assertEquals("snapshot-1", result.snapshotId());
        assertEquals("cv-1", result.contractVersionId());
        assertEquals(List.of("transform", "quality", "writer"), stages.order);
        assertEquals(1, stages.reads);
        assertEquals("snapshot-1", stages.seenSnapshotId);
        assertEquals("cv-1", stages.seenContractVersionId);
        assertArrayEquals(raw, stages.writtenBytes);
        assertEquals("order=1", stages.writtenText);
        assertEquals("store-a", stages.writtenSource);
    }

    @Test
    void zeroMatchesDoNotRunLaterStages() {
        Stages stages = new Stages();
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.CONTRACT_VERSION_UNRESOLVED, result.outcome());
        assertEquals("CONTRACT_VERSION_UNRESOLVED", result.detail());
        assertNull(result.contractVersionId());
        assertEquals(1, stages.reads);
        assertEquals(List.of(), stages.order);
    }

    @Test
    void multipleMatchesDoNotChooseOne() {
        Stages stages = new Stages();
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-old", "cv-new"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.CONTRACT_VERSION_UNRESOLVED, result.outcome());
        assertNull(result.contractVersionId());
        assertEquals(1, stages.reads);
        assertEquals(List.of(), stages.order);
    }

    @Test
    void transformFailureStopsBeforeQualityAndWriter() {
        Stages stages = new Stages();
        stages.transformFailure = "解析失败";
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.TRANSFORM_FAILED, result.outcome());
        assertEquals("解析失败", result.detail());
        assertEquals("cv-1", result.contractVersionId());
        assertEquals(List.of("transform"), stages.order);
    }

    @Test
    void qualityFailureStopsBeforeWriter() {
        Stages stages = new Stages();
        stages.qualityFailure = "质量失败";
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.QUALITY_FAILED, result.outcome());
        assertEquals("质量失败", result.detail());
        assertEquals(List.of("transform", "quality"), stages.order);
    }

    @Test
    void qualityIndeterminateDoesNotPassOrWrite() {
        Stages stages = new Stages();
        stages.indeterminate = "无法判断";
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.QUALITY_INDETERMINATE, result.outcome());
        assertEquals("无法判断", result.detail());
        assertEquals(List.of("transform", "quality"), stages.order);
    }

    @Test
    void writerFailureIsNotSuccess() {
        Stages stages = new Stages();
        stages.writerFailure = "写入失败";
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.WRITER_FAILED, result.outcome());
        assertEquals("写入失败", result.detail());
        assertEquals(List.of("transform", "quality", "writer"), stages.order);
        assertArrayEquals(bytes("order=1"), stages.writtenBytes);
    }

    @Test
    void snapshotIsFixedOnceForResolveAndTransform() {
        Stages stages = new Stages();
        ContractSnapshotReader reader = () -> {
            stages.reads++;
            String snapshotId = stages.reads == 1 ? "snapshot-1" : "snapshot-2";
            String contractVersionId = stages.reads == 1 ? "cv-1" : "cv-2";
            return snapshot(snapshotId, contractVersionId);
        };
        ContractMemoryResult result = stages.pass().execute(reader, VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.SUCCEEDED, result.outcome());
        assertEquals(1, stages.reads);
        assertEquals("snapshot-1", result.snapshotId());
        assertEquals("snapshot-1", stages.seenSnapshotId);
        assertEquals("cv-1", result.contractVersionId());
        assertEquals("cv-1", stages.seenContractVersionId);
    }

    @Test
    void messageVersionMismatchDoesNotUseSnapshotEntryVersion() {
        Stages stages = new Stages();
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), OTHER_VERSION, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.CONTRACT_VERSION_UNRESOLVED, result.outcome());
        assertNull(result.contractVersionId());
        assertEquals(1, stages.reads);
        assertEquals(List.of(), stages.order);
    }

    @Test
    void missingMessageVersionDoesNotContinueWithSnapshotEntries() {
        Stages stages = new Stages();
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"), null, bytes("order=1"), "store-a");

        assertEquals(PipelineOutcome.INPUT_REJECTED, result.outcome());
        assertNull(result.executionId());
        assertEquals(0, stages.reads);
        assertEquals(List.of(), stages.order);
    }

    @Test
    void notProvidedMessageVersionIsRejectedBeforeSnapshotRead() {
        Stages stages = new Stages();
        ContractMemoryResult result = stages.pass().execute(
                stages.reader("snapshot-1", "cv-1"),
                ExternalContractVersion.notProvided(),
                bytes("order=1"),
                "store-a");

        assertEquals(PipelineOutcome.INPUT_REJECTED, result.outcome());
        assertNull(result.executionId());
        assertEquals(0, stages.reads);
        assertEquals(List.of(), stages.order);
    }

    @Test
    void snapshotReadFailureIsNotUnresolved() {
        Stages stages = new Stages();
        ContractSnapshotReader reader = () -> {
            throw new IllegalStateException("快照读取失败");
        };

        IllegalStateException exception = assertThrows(IllegalStateException.class, () -> stages.pass().execute(
                reader, VERSION, bytes("order=1"), "store-a"));

        assertEquals("快照读取失败", exception.getMessage());
        assertEquals(List.of(), stages.order);
    }

    private static ContractSnapshot snapshot(String snapshotId, String... contractVersionIds) {
        List<SnapshotContractVersionEntry> entries = new ArrayList<>();
        for (String contractVersionId : contractVersionIds) {
            entries.add(new SnapshotContractVersionEntry(snapshotId, contractVersionId, FAMILY, VERSION));
        }
        return new ContractSnapshot(snapshotId, FAMILY, entries);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static final class Stages implements ContractTransform, QualityStage, WriterStage {

        private final List<String> order = new ArrayList<>();

        private int reads;

        private String transformFailure;

        private String qualityFailure;

        private String indeterminate;

        private String writerFailure;

        private String seenSnapshotId;

        private String seenContractVersionId;

        private byte[] writtenBytes;

        private String writtenText;

        private String writtenSource;

        private ContractMemoryPass pass() {
            return new ContractMemoryPass(this, this, this);
        }

        private ContractSnapshotReader reader(String snapshotId, String... contractVersionIds) {
            return () -> {
                reads++;
                return snapshot(snapshotId, contractVersionIds);
            };
        }

        @Override
        public TransformResult transform(PipelineExecutionContext context, ContractTransformInput input) {
            order.add("transform");
            seenSnapshotId = input.snapshotId();
            seenContractVersionId = input.contractVersionId();
            if (transformFailure != null) {
                return TransformResult.failed(transformFailure);
            }
            return TransformResult.accepted(new TransformedPayload(
                    input.ingested().rawPayload(), input.ingested().sourceName(), "order=1"));
        }

        @Override
        public QualityResult check(PipelineExecutionContext context, TransformedPayload transformed) {
            order.add("quality");
            if (qualityFailure != null) {
                return QualityResult.failed(qualityFailure);
            }
            if (indeterminate != null) {
                return QualityResult.indeterminate(indeterminate);
            }
            return QualityResult.passed(transformed);
        }

        @Override
        public WriteResult write(PipelineExecutionContext context, TransformedPayload accepted) {
            order.add("writer");
            writtenBytes = accepted.rawPayload();
            writtenText = accepted.structuredText();
            writtenSource = accepted.sourceName();
            if (writerFailure != null) {
                return WriteResult.failed(writerFailure);
            }
            return WriteResult.accepted("memory:" + context.executionId());
        }
    }
}
