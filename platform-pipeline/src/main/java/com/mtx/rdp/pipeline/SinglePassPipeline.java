package com.mtx.rdp.pipeline;

import com.mtx.rdp.core.pipeline.ConnectorResult;
import com.mtx.rdp.core.pipeline.ConnectorStage;
import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.PipelineRun;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformStage;
import com.mtx.rdp.core.pipeline.TransformedPayload;
import com.mtx.rdp.core.pipeline.WriteResult;
import com.mtx.rdp.core.pipeline.WriterStage;

/**
 * 单次内存编排。
 * <pre>
 * 1. 顺序固定为输入校验、Connector、Transform、Quality、Writer。
 * 2. 阶段由构造器传入，本类不依赖四个实现模块。
 * 3. 任一阶段失败立即返回，不调用后续阶段，也不把异常当成成功。
 * </pre>
 */
public final class SinglePassPipeline implements PipelineRun {

    static final String INPUT_DETAIL = "输入缺少原始报文或来源";

    private final ConnectorStage connector;

    private final TransformStage transform;

    private final QualityStage quality;

    private final WriterStage writer;

    public SinglePassPipeline(
        ConnectorStage connector,
        TransformStage transform,
        QualityStage quality,
        WriterStage writer) {
        if (connector == null || transform == null || quality == null || writer == null) {
            throw new IllegalArgumentException("编排阶段不能为空");
        }
        this.connector = connector;
        this.transform = transform;
        this.quality = quality;
        this.writer = writer;
    }

    /**
     * 执行一次独立编排。
     * 本次上下文只在这次调用中使用，不留给下一次执行。
     */
    public PipelineExecutionResult execute(PipelineInput input) {
        if (!acceptable(input)) {
            return PipelineExecutionResult.inputRejected(INPUT_DETAIL);
        }
        PipelineExecutionContext context = PipelineExecutionContext.create();
        Step<IngestedPayload> received = receive(context, input);
        if (received instanceof Step.Stopped<IngestedPayload> stopped) {
            return stopped.result();
        }
        Step<TransformedPayload> transformed = transform(context, ((Step.Ready<IngestedPayload>) received).value());
        if (transformed instanceof Step.Stopped<TransformedPayload> stopped) {
            return stopped.result();
        }
        Step<TransformedPayload> accepted = check(context, ((Step.Ready<TransformedPayload>) transformed).value());
        if (accepted instanceof Step.Stopped<TransformedPayload> stopped) {
            return stopped.result();
        }
        return write(context, ((Step.Ready<TransformedPayload>) accepted).value());
    }

    private Step<IngestedPayload> receive(PipelineExecutionContext context, PipelineInput input) {
        ConnectorResult received;
        try {
            received = connector.receive(context, input);
        } catch (RuntimeException exception) {
            return Step.stop(failure(context, PipelineOutcome.CONNECTOR_FAILED, detailOf(exception)));
        }
        if (received == null) {
            return Step.stop(failure(context, PipelineOutcome.CONNECTOR_FAILED, "接入结果为空"));
        }
        if (received instanceof ConnectorResult.Failed failed) {
            return Step.stop(failure(context, PipelineOutcome.CONNECTOR_FAILED, failed.detail()));
        }
        return Step.ready(((ConnectorResult.Accepted) received).payload());
    }

    private Step<TransformedPayload> transform(PipelineExecutionContext context, IngestedPayload ingested) {
        TransformResult transformed;
        try {
            transformed = transform.transform(context, ingested);
        } catch (RuntimeException exception) {
            return Step.stop(failure(context, PipelineOutcome.TRANSFORM_FAILED, detailOf(exception)));
        }
        if (transformed == null) {
            return Step.stop(failure(context, PipelineOutcome.TRANSFORM_FAILED, "转换结果为空"));
        }
        if (transformed instanceof TransformResult.Failed failed) {
            return Step.stop(failure(context, PipelineOutcome.TRANSFORM_FAILED, failed.detail()));
        }
        return Step.ready(((TransformResult.Accepted) transformed).payload());
    }

    private Step<TransformedPayload> check(PipelineExecutionContext context, TransformedPayload transformed) {
        QualityResult checked;
        try {
            checked = quality.check(context, transformed);
        } catch (RuntimeException exception) {
            return Step.stop(failure(context, PipelineOutcome.QUALITY_FAILED, detailOf(exception)));
        }
        if (checked == null) {
            return Step.stop(failure(context, PipelineOutcome.QUALITY_FAILED, "质量结果为空"));
        }
        if (checked instanceof QualityResult.Rejected rejected) {
            return Step.stop(failure(context, PipelineOutcome.QUALITY_REJECTED, rejected.detail()));
        }
        if (checked instanceof QualityResult.Failed failed) {
            return Step.stop(failure(context, PipelineOutcome.QUALITY_FAILED, failed.detail()));
        }
        if (checked instanceof QualityResult.Indeterminate indeterminate) {
            return Step.stop(failure(context, PipelineOutcome.QUALITY_INDETERMINATE, indeterminate.detail()));
        }
        return Step.ready(((QualityResult.Passed) checked).payload());
    }

    private PipelineExecutionResult write(PipelineExecutionContext context, TransformedPayload accepted) {
        WriteResult written;
        try {
            written = writer.write(context, accepted);
        } catch (RuntimeException exception) {
            return failure(context, PipelineOutcome.WRITER_FAILED, detailOf(exception));
        }
        if (written == null) {
            return failure(context, PipelineOutcome.WRITER_FAILED, "写入结果为空");
        }
        if (written instanceof WriteResult.Failed failed) {
            return failure(context, PipelineOutcome.WRITER_FAILED, failed.detail());
        }
        return new PipelineExecutionResult(
            PipelineOutcome.SUCCEEDED,
            ((WriteResult.Accepted) written).receipt(),
            context.executionId());
    }

    private static boolean acceptable(PipelineInput input) {
        if (input == null || input.sourceName() == null || input.sourceName().isBlank()) {
            return false;
        }
        byte[] rawPayload = input.rawPayload();
        return rawPayload != null && rawPayload.length > 0;
    }

    private static PipelineExecutionResult failure(
        PipelineExecutionContext context, PipelineOutcome outcome, String detail) {
        return new PipelineExecutionResult(outcome, detail, context.executionId());
    }

    private static String detailOf(RuntimeException exception) {
        String detail = exception.getMessage();
        if (detail == null || detail.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return detail;
    }

    /**
     * 同一次调用栈上的阶段去向。失败结果不放进编排器字段。
     */
    private sealed interface Step<T> permits Step.Ready, Step.Stopped {

        static <T> Step<T> ready(T value) {
            return new Ready<>(value);
        }

        static <T> Step<T> stop(PipelineExecutionResult result) {
            return new Stopped<>(result);
        }

        record Ready<T>(T value) implements Step<T> {
        }

        record Stopped<T>(PipelineExecutionResult result) implements Step<T> {
        }
    }
}
