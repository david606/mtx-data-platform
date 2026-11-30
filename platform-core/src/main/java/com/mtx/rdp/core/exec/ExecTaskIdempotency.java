package com.mtx.rdp.core.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 创建请求的内存比较。
 * 键用 {@link String#equals(Object)}。类型同样精确比较。引用按已有的 UUIDv4 相等规则。
 */
public final class ExecTaskIdempotency {

    private ExecTaskIdempotency() {
    }

    public static boolean sameRequestKey(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.equals(right);
    }

    /**
     * 相同键之下，类型和引用都一致才算同一次创建。
     */
    public static boolean sameCreation(String storedType, RawPayloadRef storedRef,
            String requestedType, RawPayloadRef requestedRef) {
        if (storedType == null || storedRef == null || requestedType == null || requestedRef == null) {
            return false;
        }
        return requestedType.equals(storedType) && requestedRef.equals(storedRef);
    }
}
