package com.mtx.rdp.writer.exec;

/**
 * 按请求键只读的结果。未知连接状态不是“没有这行”。
 */
public sealed interface DevOnlyExecRead
        permits DevOnlyExecRead.Ready, DevOnlyExecRead.Missing, DevOnlyExecRead.Unavailable {

    boolean connectionReusable();

    record Ready(DevOnlyExecSnapshot snapshot, boolean connectionReusable) implements DevOnlyExecRead {

        public Ready {
            if (snapshot == null) {
                throw new IllegalArgumentException("只读结果不能为空");
            }
        }
    }

    record Missing(boolean connectionReusable) implements DevOnlyExecRead {
    }

    record Unavailable(String detail, boolean connectionReusable) implements DevOnlyExecRead {

        public Unavailable {
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("不可读说明不能为空");
            }
        }
    }
}
