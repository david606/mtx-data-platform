package com.mtx.rdp.core.exec;

/**
 * DEV_ONLY 任务状态。
 * 只允许 PENDING 到 RUNNING，以及 RUNNING 到成功或失败。
 */
public enum ExecTaskStatus {

    PENDING,

    RUNNING,

    SUCCEEDED,

    FAILED;

    /**
     * 应用层允许的下一步。终态不能再转出。
     */
    public boolean canMoveTo(ExecTaskStatus target) {
        if (target == null) {
            return false;
        }
        return switch (this) {
            case PENDING -> target == RUNNING;
            case RUNNING -> target == SUCCEEDED || target == FAILED;
            case SUCCEEDED, FAILED -> false;
        };
    }
}
