package com.mtx.rdp.pipeline.devonly;

import com.mtx.rdp.core.standardization.NormalizationRegisterResult;
import com.mtx.rdp.core.standardization.ObservationRegisterResult;
import com.mtx.rdp.core.standardization.Presence;
import java.util.Optional;

/**
 * DEV_ONLY 单字段规范登记的结果。不是生产执行结果。
 */
public sealed interface DevOnlyRegistrationOutcome
        permits DevOnlyRegistrationOutcome.Completed, DevOnlyRegistrationOutcome.Rejected {

    /**
     * 观察登记已经执行。标准化登记只在 MAPPED 且观察登记不是 Conflict 时出现。
     */
    record Completed(
            String fieldText,
            Presence presence,
            ObservationRegisterResult observation,
            Optional<NormalizationRegisterResult> normalization) implements DevOnlyRegistrationOutcome {

        public Completed {
            if (fieldText == null || presence == null || observation == null || normalization == null) {
                throw new IllegalArgumentException("DEV_ONLY 登记结果不完整");
            }
        }
    }

    /**
     * 请求被拒绝，没有登记。
     */
    record Rejected(String reason) implements DevOnlyRegistrationOutcome {

        public Rejected {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("拒绝原因不能为空");
            }
        }
    }
}
