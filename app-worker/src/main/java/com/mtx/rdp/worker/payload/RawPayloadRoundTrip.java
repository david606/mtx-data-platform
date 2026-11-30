package com.mtx.rdp.worker.payload;

import com.mtx.rdp.core.payload.RawPayloadReadResult;
import com.mtx.rdp.core.payload.RawPayloadRef;
import com.mtx.rdp.core.payload.RawPayloadSaveResult;
import com.mtx.rdp.core.payload.RawPayloadStore;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * 单次串行保存并读回核验。
 * <pre>
 * 1. 调用方显式调用。本类不在应用启动时连接数据库，也不提交 Kafka offset。
 * 2. null 在调用保存之前失败。长度为 0 的数组继续保存。
 * 3. 只有明确成功才按引用读取。提交结果未知不重试、不再次保存。
 * 4. 长度、逐字节和 SHA-256 任一不一致都不是成功。
 * </pre>
 */
public final class RawPayloadRoundTrip {

    private static final String DIGEST = "SHA-256";

    public RawPayloadRoundTripResult check(byte[] payload, RawPayloadStore store) {
        if (store == null) {
            throw new IllegalArgumentException("原文存储不能为空");
        }
        if (payload == null) {
            return RawPayloadRoundTripResult.rejectedBeforeSave("未提供原始字节");
        }
        byte[] expected = payload.clone();
        RawPayloadSaveResult saved = store.save(expected);
        if (saved instanceof RawPayloadSaveResult.DefiniteFailure failure) {
            return RawPayloadRoundTripResult.saveFailed(failure.detail());
        }
        if (saved instanceof RawPayloadSaveResult.CommitUnknown unknown) {
            return RawPayloadRoundTripResult.commitUnknown(unknown.detail());
        }
        RawPayloadRef reference = ((RawPayloadSaveResult.Accepted) saved).reference();
        RawPayloadReadResult read = store.read(reference);
        if (read instanceof RawPayloadReadResult.Failed failed) {
            return RawPayloadRoundTripResult.readFailed(failed.detail());
        }
        if (read instanceof RawPayloadReadResult.Missing) {
            return RawPayloadRoundTripResult.readFailed("按引用没有读到正文");
        }
        byte[] actual = ((RawPayloadReadResult.Found) read).payload();
        if (actual.length != expected.length) {
            return RawPayloadRoundTripResult.mismatch("读回长度不一致");
        }
        if (!Arrays.equals(expected, actual)) {
            return RawPayloadRoundTripResult.mismatch("读回字节不一致");
        }
        if (!Arrays.equals(digest(expected), digest(actual))) {
            return RawPayloadRoundTripResult.mismatch("读回摘要不一致");
        }
        return RawPayloadRoundTripResult.matched(reference);
    }

    private static byte[] digest(byte[] payload) {
        try {
            return MessageDigest.getInstance(DIGEST).digest(payload);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }
}
