package com.mtx.rdp.transform.structure;

import com.mtx.rdp.core.pipeline.ContractTransform;
import com.mtx.rdp.core.pipeline.ContractTransformInput;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformResult;

/**
 * 把已解析的内部契约版本交给现有 UTF-8 转换。
 * <pre>
 * 1. 文本规则仍由 Utf8StructureTransform 决定，本类不增加平台字段映射。
 * 2. 缺少本次快照或内部契约版本时直接失败，不猜测版本。
 * </pre>
 */
public final class Utf8ContractTransform implements ContractTransform {

    private final Utf8StructureTransform transform;

    public Utf8ContractTransform() {
        this(new Utf8StructureTransform());
    }

    Utf8ContractTransform(Utf8StructureTransform transform) {
        if (transform == null) {
            throw new IllegalArgumentException("UTF-8 转换不能为空");
        }
        this.transform = transform;
    }

    @Override
    public TransformResult transform(PipelineExecutionContext context, ContractTransformInput input) {
        if (context == null || input == null) {
            return TransformResult.failed("转换输入不完整");
        }
        return transform.transform(context, input.ingested());
    }
}
