package com.mtx.rdp.pipeline.devonly;

/**
 * DEV_ONLY 测试快照在当前运行环境中的状态。不是生产配置中心的发布状态。
 */
public enum DevOnlySnapshotStatus {

    /**
     * 已注册，任务还不能选择。
     */
    REGISTERED,

    /**
     * 已发布。内容与注册时相同，只是允许任务选择。
     */
    PUBLISHED
}
