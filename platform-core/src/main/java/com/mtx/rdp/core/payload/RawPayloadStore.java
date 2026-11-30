package com.mtx.rdp.core.payload;

/**
 * 原文保存与按引用读取。
 * <pre>
 * 1. 正文只以 byte[] 传递。实现不得把它改成字符串、UTF-8 文本或 JSON。
 * 2. null 表示未提供字节，必须在访问数据库之前明确失败，并且不返回引用。
 * 3. 长度为 0 的数组是合法原文。
 * 4. 同一次正文保存两次，必须得到两个不同引用。
 * 5. 本接口不表示事务框架，也不暴露数据库类型。
 * </pre>
 */
public interface RawPayloadStore {

    RawPayloadSaveResult save(byte[] payload);

    RawPayloadReadResult read(RawPayloadRef reference);
}
