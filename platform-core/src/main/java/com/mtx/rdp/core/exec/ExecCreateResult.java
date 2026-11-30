package com.mtx.rdp.core.exec;

/**
 * 创建请求的结果。冲突和唯一键异常都不是创建成功。
 */
public sealed interface ExecCreateResult
        permits ExecCreateResult.Created, ExecCreateResult.Existing, ExecCreateResult.Conflict,
        ExecCreateResult.CommitUnknown, ExecCreateResult.DefiniteFailure {

    boolean connectionReusable();

    record Created(ExecTaskIdentity task, boolean connectionReusable) implements ExecCreateResult {
    }

    record Existing(ExecTaskIdentity task, boolean connectionReusable) implements ExecCreateResult {
    }

    record Conflict(String requestKey, boolean connectionReusable) implements ExecCreateResult {

        public Conflict {
            if (requestKey == null) {
                throw new IllegalArgumentException("冲突请求键不能为空");
            }
        }
    }

    record CommitUnknown(String detail, boolean connectionReusable) implements ExecCreateResult {

        public CommitUnknown {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("未知提交说明不能为空");
            }
            connectionReusable = false;
        }
    }

    record DefiniteFailure(String detail, boolean connectionReusable) implements ExecCreateResult {

        public DefiniteFailure {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("失败说明不能为空");
            }
        }
    }
}
