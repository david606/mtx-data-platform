package com.mtx.rdp.worker.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 按引用提供预期摘要。没有预期时返回 null，调用方不得因此调用 Pipeline。
 */
@FunctionalInterface
public interface PayloadDigestCheck {

    PayloadDigestExpectation expectedFor(RawPayloadRef reference);
}
