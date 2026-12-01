package com.mtx.rdp.writer.payload;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 按引用一次读取 DEV_ONLY 探针行的正文、长度和 SHA-256。
 * 不扩展通用 RawPayloadStore。
 */
@FunctionalInterface
public interface DevOnlyRawPayloadIntegrityReader {

    DevOnlyRawPayloadIntegrity readIntegrity(RawPayloadRef reference);
}
