package com.mtx.rdp.quality.structure;

import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.QualityResult;
import com.mtx.rdp.core.pipeline.QualityStage;
import com.mtx.rdp.core.pipeline.TransformedPayload;

/**
 * 最小结构检查。
 * <pre>
 * 1. 结构化文本至少包含一段「字段名=非空值」。
 * 2. 不满足时拒绝，不表示检查过程本身失败。
 * 3. 不解释字段含义，不调用 Writer，也不扩展成规则引擎。
 * </pre>
 */
public final class RequiredStructureCheck implements QualityStage {

    static final String INCOMPLETE = "结构缺少字段";

    @Override
    public QualityResult check(PipelineExecutionContext context, TransformedPayload transformed) {
        if (context == null || transformed == null) {
            throw new IllegalArgumentException("质量输入不完整");
        }
        if (!hasField(transformed.structuredText())) {
            return QualityResult.rejected(INCOMPLETE);
        }
        return QualityResult.passed(transformed);
    }

    private static boolean hasField(String text) {
        int separator = text.indexOf('=');
        if (separator <= 0 || separator == text.length() - 1) {
            return false;
        }
        return !text.substring(0, separator).isBlank() && !text.substring(separator + 1).isBlank();
    }
}
