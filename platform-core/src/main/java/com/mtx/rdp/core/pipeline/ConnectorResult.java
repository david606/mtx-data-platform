package com.mtx.rdp.core.pipeline;

/**
 * Connector 的阶段结果。失败时不提供接入报文。
 */
public sealed interface ConnectorResult permits ConnectorResult.Accepted, ConnectorResult.Failed {

    static ConnectorResult accepted(IngestedPayload payload) {
        return new Accepted(payload);
    }

    static ConnectorResult failed(String detail) {
        return new Failed(detail);
    }

    record Accepted(IngestedPayload payload) implements ConnectorResult {

        public Accepted {
            if (payload == null) {
                throw new IllegalArgumentException("接入报文不能为空");
            }
        }
    }

    record Failed(String detail) implements ConnectorResult {

        public Failed {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("接入失败说明不能为空");
            }
        }
    }
}
