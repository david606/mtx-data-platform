package com.mtx.rdp.writer.exec;

import com.mtx.rdp.core.payload.RawPayloadRef;
import java.time.Instant;
import java.util.List;

/**
 * 启动时对遗留 RUNNING 的只读结果。空列表表示没有遗留任务，不是扫描失败。
 */
public sealed interface DevOnlyRunningRead permits DevOnlyRunningRead.Found, DevOnlyRunningRead.Unavailable {

    boolean connectionReusable();

    /**
     * 一次只读看到的遗留任务。没有未完成 Attempt 时，尝试标识都为空。
     */
    record Task(
            RawPayloadRef taskId,
            String workerId,
            Instant startedAt,
            RawPayloadRef attemptId,
            String attemptWorkerId,
            Instant attemptStartedAt) {

        public Task {
            if (taskId == null || workerId == null || workerId.isBlank() || startedAt == null) {
                throw new IllegalArgumentException("遗留任务标识不完整");
            }
            if (attemptId == null) {
                if (attemptWorkerId != null || attemptStartedAt != null) {
                    throw new IllegalArgumentException("未完成尝试标识不完整");
                }
            } else if (attemptWorkerId == null || attemptWorkerId.isBlank() || attemptStartedAt == null) {
                throw new IllegalArgumentException("未完成尝试标识不完整");
            }
        }
    }

    record Found(List<Task> tasks, boolean connectionReusable) implements DevOnlyRunningRead {

        public Found {
            if (tasks == null) {
                throw new IllegalArgumentException("遗留任务列表不能为空");
            }
            tasks = List.copyOf(tasks);
        }
    }

    record Unavailable(String detail, boolean connectionReusable) implements DevOnlyRunningRead {

        public Unavailable {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("不可读说明不能为空");
            }
        }
    }
}
