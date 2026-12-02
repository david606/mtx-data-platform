package com.mtx.rdp.core.standardization;

/**
 * 字段事实的执行状态
 * <pre>
 * 1. 只有 MAPPED、UNMAPPED、CONFLICT 三种。
 * 2. 不是加载批次处置，也不是任务终态。
 * 3. MAPPED 只表示这次引用了哪一版映射，不表示业务语义已经确认。
 * </pre>
 */
public enum FieldExecutionStatus {

    MAPPED,
    UNMAPPED,
    CONFLICT
}
