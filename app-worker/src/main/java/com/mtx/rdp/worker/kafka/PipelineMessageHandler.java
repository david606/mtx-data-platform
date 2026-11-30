package com.mtx.rdp.worker.kafka;

import com.mtx.rdp.core.consumption.ConsumptionDisposition;
import com.mtx.rdp.core.consumption.ConsumptionHandling;
import com.mtx.rdp.core.pipeline.PipelineExecutionResult;
import com.mtx.rdp.core.pipeline.PipelineInput;
import com.mtx.rdp.core.pipeline.PipelineOutcome;
import com.mtx.rdp.core.pipeline.PipelineRun;

/**
 * 把原始字节交给现有单次编排。
 * <pre>
 * 1. 来源名称来自配置，不从消息内容推导事件身份。
 * 2. 空消息不进入 Pipeline。
 * 3. 本类不提交 Offset。
 * </pre>
 */
public final class PipelineMessageHandler {

    static final String INVALID_INPUT = "消息缺少原始字节或来源";

    private final PipelineRun pipeline;

    private final String sourceName;

    public PipelineMessageHandler(PipelineRun pipeline, String sourceName) {
        if (pipeline == null) {
            throw new IllegalArgumentException("编排不能为空");
        }
        this.pipeline = pipeline;
        this.sourceName = sourceName;
    }

    public ConsumptionHandling handle(byte[] value) {
        if (sourceName == null || sourceName.isBlank() || value == null || value.length == 0) {
            return ConsumptionHandling.inputInvalid(INVALID_INPUT);
        }
        try {
            return fromPipeline(pipeline.execute(new PipelineInput(value, sourceName)));
        } catch (RuntimeException exception) {
            String detail = exception.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = exception.getClass().getSimpleName();
            }
            return ConsumptionHandling.adapterFailed(detail);
        }
    }

    private static ConsumptionHandling fromPipeline(PipelineExecutionResult result) {
        if (result.outcome() == PipelineOutcome.SUCCEEDED) {
            return new ConsumptionHandling(
                    ConsumptionDisposition.PIPELINE_SUCCEEDED, result.detail(), result.executionId());
        }
        if (result.outcome() == PipelineOutcome.INPUT_REJECTED) {
            return ConsumptionHandling.inputInvalid(result.detail());
        }
        if (result.outcome() == PipelineOutcome.QUALITY_REJECTED) {
            return new ConsumptionHandling(
                    ConsumptionDisposition.PIPELINE_REJECTED, result.detail(), result.executionId());
        }
        return new ConsumptionHandling(
                ConsumptionDisposition.PIPELINE_FAILED, result.detail(), result.executionId());
    }
}
