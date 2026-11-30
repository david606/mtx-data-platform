package com.mtx.rdp.core.pipeline;

/**
 * Transform 的阶段结果。解析失败和成功分开表示。
 */
public sealed interface TransformResult permits TransformResult.Accepted, TransformResult.Failed {

    static TransformResult accepted(TransformedPayload payload) {
        return new Accepted(payload);
    }

    static TransformResult failed(String detail) {
        return new Failed(detail);
    }

    record Accepted(TransformedPayload payload) implements TransformResult {

        public Accepted {
            if (payload == null) {
                throw new IllegalArgumentException("转换结果不能为空");
            }
        }
    }

    record Failed(String detail) implements TransformResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("转换失败说明不能为空");
            }
        }
    }
}
