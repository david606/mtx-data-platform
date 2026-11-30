package com.mtx.rdp.core.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 创建比较所需要的任务身份。
 * 不包含正文，也不推测尚未读到的状态。
 */
public record ExecTaskIdentity(
        RawPayloadRef taskId,
        String requestKey,
        String taskType,
        RawPayloadRef rawPayloadRef) {

    public ExecTaskIdentity {
        if (taskId == null || requestKey == null || taskType == null || rawPayloadRef == null) {
            throw new IllegalArgumentException("任务身份不完整");
        }
    }
}
