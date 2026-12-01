package com.mtx.rdp.writer.doris;

/**
 * 一次 Stream Load 的结果。
 * <pre>
 * 1. 成功只表示 Doris 明确返回 Success，过滤行数为 0，且加载行数等于本次提交行数。
 * 2. 明确失败表示请求没有发出，或 Doris 明确拒绝且加载行数为 0。
 * 3. 部分成功表示响应里已经有加载行，不能再当作没有写过。
 * 4. 结果未知表示超时、传输中断、响应无法归类、Publish Timeout 或 Label Already Exists。
 * 5. 部分成功和结果未知都禁止重放。本类型不发起下一次请求。
 * </pre>
 */
public sealed interface DorisWriteOutcome
        permits DorisWriteOutcome.Succeeded, DorisWriteOutcome.Failed, DorisWriteOutcome.Partial,
        DorisWriteOutcome.Unknown {

    String label();

    /**
     * 部分成功和结果未知不能换一个新标签再写一遍。
     */
    default boolean forbidsReplay() {
        return this instanceof Partial || this instanceof Unknown;
    }

    static DorisWriteOutcome succeeded(String label, long loadedRows) {
        return new Succeeded(label, loadedRows);
    }

    static DorisWriteOutcome failed(String label, String detail) {
        return new Failed(label, detail);
    }

    static DorisWriteOutcome partial(String label, long loadedRows, long filteredRows, String detail) {
        return new Partial(label, loadedRows, filteredRows, detail);
    }

    static DorisWriteOutcome unknown(String label, String detail) {
        return new Unknown(label, detail);
    }

    record Succeeded(String label, long loadedRows) implements DorisWriteOutcome {

        public Succeeded {
            requireLabel(label);
            if (loadedRows < 1) {
                throw new IllegalArgumentException("成功加载行数必须大于 0");
            }
        }
    }

    record Failed(String label, String detail) implements DorisWriteOutcome {

        public Failed {
            if (label == null) {
                throw new IllegalArgumentException("写入标签不能为空");
            }
            requireDetail(detail);
        }
    }

    record Partial(String label, long loadedRows, long filteredRows, String detail) implements DorisWriteOutcome {

        public Partial {
            requireLabel(label);
            if (loadedRows < 1) {
                throw new IllegalArgumentException("部分成功必须已经加载至少一行");
            }
            if (filteredRows < 0) {
                throw new IllegalArgumentException("过滤行数无效");
            }
            requireDetail(detail);
        }
    }

    record Unknown(String label, String detail) implements DorisWriteOutcome {

        public Unknown {
            if (label == null) {
                throw new IllegalArgumentException("写入标签不能为空");
            }
            requireDetail(detail);
        }
    }

    private static void requireLabel(String label) {
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("写入标签不能为空");
        }
    }

    private static void requireDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("写入结果说明不能为空");
        }
    }
}
