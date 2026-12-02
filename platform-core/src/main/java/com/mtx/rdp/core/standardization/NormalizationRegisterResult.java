package com.mtx.rdp.core.standardization;

/**
 * 一次标准化身份登记的结果。
 * <pre>
 * 1. Accepted 表示本次写入了该标准化身份的唯一登记。
 * 2. Existing 表示同一标准化身份、同一摘要已经登记，返回先写下的登记。
 * 3. Conflict 表示同一标准化身份已经登记但摘要不同；保留先写下的登记，不覆盖。
 * 4. Rejected 表示观察事实尚未登记，或事实不是 MAPPED，因此不产生标准化身份。
 * 5. 本结果不是新的金额执行状态，也不是 Pipeline 错误码。
 * </pre>
 */
public sealed interface NormalizationRegisterResult
        permits NormalizationRegisterResult.Accepted,
        NormalizationRegisterResult.Existing,
        NormalizationRegisterResult.Conflict,
        NormalizationRegisterResult.Rejected {

    /**
     * 本次新登记成功。
     */
    record Accepted(NormalizationRegistration registered) implements NormalizationRegisterResult {

        public Accepted {
            if (registered == null) {
                throw new IllegalArgumentException("新登记不能为空");
            }
        }
    }

    /**
     * 复用已有登记。
     */
    record Existing(NormalizationRegistration registered) implements NormalizationRegisterResult {

        public Existing {
            if (registered == null) {
                throw new IllegalArgumentException("已有登记不能为空");
            }
        }
    }

    /**
     * 身份已存在且摘要不同，停止且不覆盖。
     */
    record Conflict(NormalizationRegistration registered) implements NormalizationRegisterResult {

        public Conflict {
            if (registered == null) {
                throw new IllegalArgumentException("冲突时必须返回已有登记");
            }
        }
    }

    /**
     * 不具备产生标准化身份的条件。观察侧登记保持不变。
     */
    record Rejected(String detail) implements NormalizationRegisterResult {

        public Rejected {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("拒绝说明不能为空");
            }
        }
    }
}
