package com.mtx.rdp.core.standardization;

/**
 * 一次观察身份登记的结果。
 * <pre>
 * 1. Accepted 表示本次写入了该观察身份的唯一事实。
 * 2. Existing 表示同一观察身份、同一摘要且同一执行状态已经登记，返回先写下的事实。
 * 3. Conflict 表示同一观察身份已经登记，但摘要或执行状态不同；保留先写下的事实，不覆盖。
 * 4. 本结果不是 Pipeline 错误码，也不表示加载批次处置。
 * </pre>
 */
public sealed interface ObservationRegisterResult
        permits ObservationRegisterResult.Accepted,
        ObservationRegisterResult.Existing,
        ObservationRegisterResult.Conflict {

    /**
     * 登记表中该观察身份对应的事实。冲突时仍是先写下的事实。
     */
    FieldFact registered();

    /**
     * 本次新登记成功。
     */
    record Accepted(FieldFact registered) implements ObservationRegisterResult {

        public Accepted {
            if (registered == null) {
                throw new IllegalArgumentException("新登记的字段事实不能为空");
            }
        }
    }

    /**
     * 复用已有登记。
     */
    record Existing(FieldFact registered) implements ObservationRegisterResult {

        public Existing {
            if (registered == null) {
                throw new IllegalArgumentException("已有字段事实不能为空");
            }
        }
    }

    /**
     * 身份已存在且内容或状态不同，停止且不覆盖。
     */
    record Conflict(FieldFact registered) implements ObservationRegisterResult {

        public Conflict {
            if (registered == null) {
                throw new IllegalArgumentException("冲突时必须返回已有字段事实");
            }
        }
    }
}
