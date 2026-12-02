package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.FieldExecutionStatus;
import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.util.Optional;

/**
 * DEV_ONLY JSON 单字段处理结果。不是生产执行结果。
 */
public sealed interface DevOnlyJsonFieldOutcome
        permits DevOnlyJsonFieldOutcome.Registered,
        DevOnlyJsonFieldOutcome.NotScalar,
        DevOnlyJsonFieldOutcome.Rejected {

    /**
     * 透传字面量的说明。这不是正式业务标准值。
     */
    String PASSTHROUGH_NOTE = "DEV_ONLY 透传字面量，不是正式标准值";

    /**
     * 已按提取结果登记观察。标准化登记只在映射允许且观察不是 Conflict 时出现。
     */
    record Registered(
            Presence presence,
            Optional<String> literal,
            FieldExecutionStatus executionStatus,
            ObservationRegisterResult observation,
            Optional<NormalizationRegisterResult> normalization,
            String normalizationNote) implements DevOnlyJsonFieldOutcome {

        public Registered {
            if (presence == null || literal == null || executionStatus == null
                    || observation == null || normalization == null || normalizationNote == null) {
                throw new IllegalArgumentException("DEV_ONLY JSON 登记结果不完整");
            }
        }
    }

    /**
     * 对象、数组或布尔值。没有登记为标量字段事实。
     */
    record NotScalar(String valueKind) implements DevOnlyJsonFieldOutcome {

        public NotScalar {
            if (valueKind == null || valueKind.isBlank()) {
                throw new IllegalArgumentException("非标量提取状态不能为空");
            }
        }
    }

    /**
     * 报文或请求被拒绝，没有登记。
     */
    record Rejected(String reason) implements DevOnlyJsonFieldOutcome {

        public Rejected {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("拒绝原因不能为空");
            }
        }
    }
}
