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
 * 4. 长度、逐字节和 SHA-256 都以进入方法时的独立副本为准。交给存储的是另一份副本。
 * 5. 保存结果标明连接不可复用时，不再读取。明确失败也会带上该标志。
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
        byte[] baseline = payload.clone();
        RawPayloadSaveResult saved = store.save(baseline.clone());
        if (saved instanceof RawPayloadSaveResult.DefiniteFailure failure) {
            return RawPayloadRoundTripResult.saveFailed(failure.detail(), failure.connectionReusable());
        }
        if (saved instanceof RawPayloadSaveResult.CommitUnknown unknown) {
            return RawPayloadRoundTripResult.commitUnknown(unknown.detail());
        }
        RawPayloadSaveResult.Accepted accepted = (RawPayloadSaveResult.Accepted) saved;
        if (!accepted.connectionReusable()) {
            return RawPayloadRoundTripResult.connectionDiscarded(accepted.reference());
        }
        RawPayloadRef reference = accepted.reference();
        byte[] expected = baseline;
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
