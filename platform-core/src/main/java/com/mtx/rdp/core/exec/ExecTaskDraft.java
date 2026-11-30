package com.mtx.rdp.core.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;

/**
 * 一次创建请求。
 * requestKey 按原文字保留，不 trim，不转小写，也不做 Unicode 规范化。
 */
public record ExecTaskDraft(String requestKey, String taskType, RawPayloadRef rawPayloadRef) {

    public static final int REQUEST_KEY_MAX_CODE_POINTS = 64;

    public static final int TASK_TYPE_MAX_CODE_POINTS = 32;

    public ExecTaskDraft {
        if (requestKey == null) {
            throw new IllegalArgumentException("请求键不能为空");
        }
        if (requestKey.codePointCount(0, requestKey.length()) > REQUEST_KEY_MAX_CODE_POINTS) {
            throw new IllegalArgumentException("请求键超过 64 个字符");
        }
        if (taskType == null || taskType.isEmpty()) {
            throw new IllegalArgumentException("任务类型不能为空");
        }
        if (taskType.codePointCount(0, taskType.length()) > TASK_TYPE_MAX_CODE_POINTS) {
            throw new IllegalArgumentException("任务类型超过 32 个字符");
        }
        if (rawPayloadRef == null) {
            throw new IllegalArgumentException("原文引用不能为空");
        }
    }
}
