package com.mtx.rdp.core.pipeline;

/**
 * Writer 的阶段结果。接受只表示这次内存写入返回了回执。
 */
public sealed interface WriteResult permits WriteResult.Accepted, WriteResult.Failed {

    static WriteResult accepted(String receipt) {
        return new Accepted(receipt);
    }

    static WriteResult failed(String detail) {
        return new Failed(detail);
    }

    record Accepted(String receipt) implements WriteResult {

        public Accepted {
            if (receipt == null || receipt.isBlank()) {
                throw new IllegalArgumentException("写入回执不能为空");
            }
        }
    }

    record Failed(String detail) implements WriteResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("写入失败说明不能为空");
            }
        }
    }
}
