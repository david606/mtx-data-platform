package com.mtx.rdp.core.standardization;

/**
 * 同一任务上固定规则版本的查找键
 * <pre>
 * 1. 由 observationIdentity、taskId 和阶段标记组成。
 * 2. 两个规则版本是记录内容，不是查找键的一部分。
 * 3. versionFixKey 不是对外结果身份，只查找本任务已经固定的版本。
 * </pre>
 */
public record VersionFixKey(
        ObservationIdentity observationIdentity,
        String taskId,
        Stage stage) {

    public VersionFixKey {
        if (observationIdentity == null) {
            throw new IllegalArgumentException("版本固定键缺少观察身份");
        }
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("版本固定键缺少 taskId");
        }
        if (stage == null) {
            throw new IllegalArgumentException("版本固定键缺少阶段标记");
        }
    }

    /**
     * 版本固定的阶段标记。当前只有标准化阶段。
     */
    public enum Stage {
        NORMALIZATION
    }
}
