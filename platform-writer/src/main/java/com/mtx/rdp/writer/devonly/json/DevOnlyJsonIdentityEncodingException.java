package com.mtx.rdp.writer.devonly.json;

/**
 * 身份字段无法按批准的 UTF-8 字节规则写入。消息不含字段原文。
 */
final class DevOnlyJsonIdentityEncodingException extends IllegalArgumentException {

    private final boolean tooLong;

    DevOnlyJsonIdentityEncodingException(boolean tooLong) {
        super(tooLong ? "身份字段超过 UTF-8 字节上限" : "身份字段不是合法 UTF-8");
        this.tooLong = tooLong;
    }

    boolean tooLong() {
        return tooLong;
    }
}
