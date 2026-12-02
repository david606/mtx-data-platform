package com.mtx.rdp.core.standardization;

/**
 * 字段路径在报文中的形态
 * <pre>
 * 1. ABSENT、PRESENT_NULL、EMPTY_STRING、NUMERIC_ZERO 都是 fieldCode=OK 的形态，不能互相顶替。
 * 2. NON_SCALAR 在提取阶段对应 TYPE_MISMATCH，不形成字段事实。
 * 3. 本枚举不解析数值、不判断业务含义。
 * </pre>
 */
public enum Presence {

    ABSENT,
    PRESENT_NULL,
    EMPTY_STRING,
    NUMERIC_ZERO,
    NUMERIC_TEXT,
    OTHER_TEXT,
    NON_SCALAR;

    /**
     * 该形态能否进入字段事实。NON_SCALAR 不形成字段事实。
     */
    public boolean canFormFieldFact() {
        return this != NON_SCALAR;
    }
}
