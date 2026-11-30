package com.mtx.rdp.core.pipeline;

/**
 * Quality 的阶段结果。
 * 拒绝和检查异常是两种结果，都不表示已经写入。
 */
public sealed interface QualityResult permits QualityResult.Passed, QualityResult.Rejected, QualityResult.Failed {

    static QualityResult passed(TransformedPayload payload) {
        return new Passed(payload);
    }

    static QualityResult rejected(String detail) {
        return new Rejected(detail);
    }

    static QualityResult failed(String detail) {
        return new Failed(detail);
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
}
