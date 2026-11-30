package com.mtx.rdp.transform.structure;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

import com.mtx.rdp.core.pipeline.IngestedPayload;
import com.mtx.rdp.core.pipeline.PipelineExecutionContext;
import com.mtx.rdp.core.pipeline.TransformResult;
import com.mtx.rdp.core.pipeline.TransformStage;
import com.mtx.rdp.core.pipeline.TransformedPayload;

/**
 * UTF-8 文本转换。
 * <pre>
 * 1. 合法且非空白的 UTF-8 文本视为解析成功。
 * 2. 非法字节或空白文本视为解析失败。
 * 3. 不计算金额，也不分配标准化规则版本。
 * </pre>
 */
public final class Utf8StructureTransform implements TransformStage {

    @Override
    public TransformResult transform(PipelineExecutionContext context, IngestedPayload ingested) {
        if (context == null || ingested == null) {
            return TransformResult.failed("转换输入不完整");
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            String text = decoder.decode(ByteBuffer.wrap(ingested.rawPayload())).toString();
            if (text.isBlank()) {
                return TransformResult.failed("报文不是可解析文本");
            }
            return TransformResult.accepted(new TransformedPayload(
                    ingested.rawPayload(), ingested.sourceName(), text));
        } catch (CharacterCodingException exception) {
            return TransformResult.failed("报文不是合法的 UTF-8 文本");
        }
    }
}
