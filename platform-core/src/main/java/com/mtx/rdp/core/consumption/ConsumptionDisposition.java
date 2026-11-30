package com.mtx.rdp.core.consumption;

/**
 * 一次消费处理的结果类别。
 * 不表示 Offset 已提交，也不表示消息已经可靠保存。
 */
public enum ConsumptionDisposition {

    PIPELINE_SUCCEEDED,

    PIPELINE_REJECTED,

    PIPELINE_FAILED,

    ADAPTER_FAILED,

    INPUT_INVALID
}
