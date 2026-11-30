package com.mtx.rdp.core.consumption;

/**
 * 一次消费处理结果。
 * <pre>
 * 1. 进入 Pipeline 的结果保留本次执行标识。
 * 2. 输入无效和适配异常没有执行标识。
 * 3. 结果里没有业务事件身份。
 * </pre>
 */
public record ConsumptionHandling(
        ConsumptionDisposition disposition,
        String detail,
        String executionId) {

    public ConsumptionHandling {
        if (disposition == null) {
            throw new IllegalArgumentException("消费处理类别不能为空");
        }
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("消费处理说明不能为空");
        }
        if (disposition == ConsumptionDisposition.ADAPTER_FAILED
                || disposition == ConsumptionDisposition.INPUT_INVALID) {
            executionId = null;
        } else if (executionId == null || executionId.isBlank()) {
            throw new IllegalArgumentException("Pipeline 处理结果必须带有执行标识");
        }
    }

    public static ConsumptionHandling inputInvalid(String detail) {
        return new ConsumptionHandling(ConsumptionDisposition.INPUT_INVALID, detail, null);
    }

    public static ConsumptionHandling adapterFailed(String detail) {
        return new ConsumptionHandling(ConsumptionDisposition.ADAPTER_FAILED, detail, null);
    }
}
