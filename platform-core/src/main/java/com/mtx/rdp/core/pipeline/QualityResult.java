package com.mtx.rdp.core.pipeline;

/**
 * Quality 的阶段结果。
 * 拒绝、检查异常和无法判断是三种非通过结果，都不表示已经写入。
 */
public sealed interface QualityResult
        permits QualityResult.Passed, QualityResult.Rejected, QualityResult.Failed, QualityResult.Indeterminate {

    static QualityResult passed(TransformedPayload payload) {
        return new Passed(payload);
    }

    static QualityResult rejected(String detail) {
        return new Rejected(detail);
    }

    static QualityResult failed(String detail) {
        return new Failed(detail);
    }

    static QualityResult indeterminate(String detail) {
        return new Indeterminate(detail);
    }

    record Passed(TransformedPayload payload) implements QualityResult {

        public Passed {
            if (payload == null) {
                throw new IllegalArgumentException("质量通过的数据不能为空");
            }
        }
    }

    record Rejected(String detail) implements QualityResult {

        public Rejected {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("质量拒绝说明不能为空");
            }
        }
    }

    record Failed(String detail) implements QualityResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("质量异常说明不能为空");
            }
        }
    }

    /**
     * 检查不能得出通过或拒绝。调用方不得把它当成通过。
     */
    record Indeterminate(String detail) implements QualityResult {

        public Indeterminate {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("质量无法判断的说明不能为空");
            }
        }
    }
}
