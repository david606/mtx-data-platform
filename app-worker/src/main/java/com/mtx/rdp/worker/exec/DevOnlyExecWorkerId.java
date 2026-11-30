package com.mtx.rdp.worker.exec;

import java.util.UUID;

/**
 * 一次进程启动生成的执行者标识。
 * 文本是 UUIDv4 的 36 字符小写形式，不写入第二套二进制。
 */
public final class DevOnlyExecWorkerId {

    private final String text;

    private DevOnlyExecWorkerId(String text) {
        this.text = text;
    }

    public static DevOnlyExecWorkerId generate() {
        return new DevOnlyExecWorkerId(UUID.randomUUID().toString());
    }

    public String text() {
        return text;
    }
}
