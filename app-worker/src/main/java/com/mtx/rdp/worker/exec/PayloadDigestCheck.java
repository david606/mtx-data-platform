package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 早期按引用提供内存预期的入口。当前 Worker 不再调用它。
 * 预期长度和 SHA-256 只来自 DEV_ONLY 探针行的同一次读取。
 */
@FunctionalInterface
public interface PayloadDigestCheck {

    PayloadDigestExpectation expectedFor(RawPayloadRef reference);
}
