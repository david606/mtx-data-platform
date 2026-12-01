package com.mtx.rdp.pipeline;

import com.mtx.rdp.core.contract.ContractSnapshot;
import com.mtx.rdp.core.contract.ContractSnapshotReader;
import com.mtx.rdp.core.contract.ContractVersionUniqueness;
import com.mtx.rdp.core.contract.ExternalContractVersion;
import com.mtx.rdp.core.contract.ContractVersionUniquenessQuery;
import com.mtx.rdp.core.contract.ContractVersionUniquenessResult;
import com.mtx.rdp.core.contract.InternalContractVersionId;
import com.mtx.rdp.core.pipeline.ContractTransform;
import com.mtx.rdp.core.pipeline.ContractTransformInput;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;

import java.util.List;

/**
 * 固定契约快照后的单次内存编排。
 * <pre>
 * 1. 每次调用只读取一次快照。报文外部版本单独传入，不从快照字段推导。
 * 2. 唯一解析后按转换、质量、内存写入的顺序各执行一次。
 * 3. 未解析、转换失败、质量未通过或写入失败都停止，不把异常写成成功。
 * 4. 不连接数据库、Kafka 或 Doris，也不重试。
 * </pre>
 */
public final class ContractMemoryPass {

    private final ContractTransform transform;

    private final QualityStage quality;

    private final WriterStage writer;

    public ContractMemoryPass(ContractTransform transform, QualityStage quality, WriterStage writer) {
        if (transform == null || quality == null || writer == null) {
            throw new IllegalArgumentException("编排阶段不能为空");
        }
        this.transform = transform;
        this.quality = quality;
        this.writer = writer;
    }

    /**
     * 处理一条内存请求。
     * 快照在本次调用开始时固定，报文外部版本使用调用方传入的值。
     */
    public ContractMemoryResult execute(
        ContractSnapshotReader snapshotReader,
        ExternalContractVersion messageExternalVersion,
        byte[] rawPayload,
        String sourceName) {

        if (snapshotReader == null) {
            throw new IllegalArgumentException("契约快照读取不能为空");
        }
        if (!explicitMessageVersion(messageExternalVersion) || !acceptable(rawPayload, sourceName)) {
            return new ContractMemoryResult(
                PipelineOutcome.INPUT_REJECTED, "输入缺少原始报文、来源或报文外部版本", null, null, null);
        }
        ContractSnapshot snapshot = snapshotReader.read();
        if (snapshot == null) {
            throw new IllegalArgumentException("已固定的契约快照不能为空");
        }

        ContractSnapshot fixed = new ContractSnapshot(
            snapshot.snapshotId(),
            snapshot.contractFamilyId(),
            List.copyOf(snapshot.entries()));

        PipelineExecutionContext context = PipelineExecutionContext.create();
        ContractVersionUniquenessResult resolved = ContractVersionUniqueness.resolve(new ContractVersionUniquenessQuery(
            fixed.snapshotId(),
            messageExternalVersion,
            InternalContractVersionId.absent(),
            fixed.contractFamilyId(),
            fixed.entries()));

        if (!(resolved instanceof ContractVersionUniquenessResult.Resolved unique)) {
            return new ContractMemoryResult(
                PipelineOutcome.CONTRACT_VERSION_UNRESOLVED,
                ContractVersionUniquenessResult.CONTRACT_VERSION_UNRESOLVED,
                context.executionId(),
                fixed.snapshotId(),
                null);
        }

        IngestedPayload ingested = new IngestedPayload(rawPayload, sourceName);
        TransformResult transformed = transform(context, new ContractTransformInput(
            fixed.snapshotId(), unique.contractVersionId(), ingested));
        if (!(transformed instanceof TransformResult.Accepted accepted)) {
            return failed(context, fixed, unique.contractVersionId(), PipelineOutcome.TRANSFORM_FAILED, transformed);
        }

        QualityResult checked = check(context, accepted.payload());
        if (!(checked instanceof QualityResult.Passed passed)) {
            return qualityFailure(context, fixed, unique.contractVersionId(), checked);
        }

        return write(context, fixed, unique.contractVersionId(), passed.payload());
    }

    private TransformResult transform(PipelineExecutionContext context, ContractTransformInput input) {
        try {
            TransformResult transformed = transform.transform(context, input);
            if (transformed == null) {
                return TransformResult.failed("转换结果为空");
            }
            return transformed;
        } catch (RuntimeException exception) {
            return TransformResult.failed(detailOf(exception));
        }
    }

    private QualityResult check(PipelineExecutionContext context, TransformedPayload transformed) {
        try {
            QualityResult checked = quality.check(context, transformed);
            if (checked == null) {
                return QualityResult.failed("质量结果为空");
            }
            return checked;
        } catch (RuntimeException exception) {
            return QualityResult.failed(detailOf(exception));
        }
    }

    private ContractMemoryResult write(
        PipelineExecutionContext context,
        ContractSnapshot snapshot,
        String contractVersionId,
        TransformedPayload accepted) {
        WriteResult written;
        try {
            written = writer.write(context, accepted);
        } catch (RuntimeException exception) {
            return stage(context, snapshot, contractVersionId, PipelineOutcome.WRITER_FAILED, detailOf(exception));
        }
        if (written == null) {
            return stage(context, snapshot, contractVersionId, PipelineOutcome.WRITER_FAILED, "写入结果为空");
        }
        if (written instanceof WriteResult.Failed failed) {
            return stage(context, snapshot, contractVersionId, PipelineOutcome.WRITER_FAILED, failed.detail());
        }
        return stage(
            context,
            snapshot,
            contractVersionId,
            PipelineOutcome.SUCCEEDED,
            ((WriteResult.Accepted) written).receipt());
    }

    private static ContractMemoryResult failed(
        PipelineExecutionContext context,
        ContractSnapshot snapshot,
        String contractVersionId,
        PipelineOutcome outcome,
        TransformResult transformed) {
        String detail = "转换结果为空";
        if (transformed instanceof TransformResult.Failed failed) {
            detail = failed.detail();
        }
        return stage(context, snapshot, contractVersionId, outcome, detail);
    }

    private static ContractMemoryResult qualityFailure(
        PipelineExecutionContext context,
        ContractSnapshot snapshot,
        String contractVersionId,
        QualityResult checked) {
        if (checked instanceof QualityResult.Rejected rejected) {
            return stage(context, snapshot, contractVersionId, PipelineOutcome.QUALITY_REJECTED, rejected.detail());
        }
        if (checked instanceof QualityResult.Indeterminate indeterminate) {
            return stage(
                context, snapshot, contractVersionId, PipelineOutcome.QUALITY_INDETERMINATE, indeterminate.detail());
        }
        String detail = "质量结果为空";
        if (checked instanceof QualityResult.Failed failed) {
            detail = failed.detail();
        }
        return stage(context, snapshot, contractVersionId, PipelineOutcome.QUALITY_FAILED, detail);
    }

    private static ContractMemoryResult stage(
        PipelineExecutionContext context,
        ContractSnapshot snapshot,
        String contractVersionId,
        PipelineOutcome outcome,
        String detail) {
        return new ContractMemoryResult(
            outcome, detail, context.executionId(), snapshot.snapshotId(), contractVersionId);
    }

    private static boolean explicitMessageVersion(ExternalContractVersion messageExternalVersion) {
        return messageExternalVersion != null && !messageExternalVersion.isNotProvided();
    }

    private static boolean acceptable(byte[] rawPayload, String sourceName) {
        return sourceName != null && !sourceName.isBlank() && rawPayload != null && rawPayload.length > 0;
    }

    private static String detailOf(RuntimeException exception) {
        String detail = exception.getMessage();
        if (detail == null || detail.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return detail;
    }
}
