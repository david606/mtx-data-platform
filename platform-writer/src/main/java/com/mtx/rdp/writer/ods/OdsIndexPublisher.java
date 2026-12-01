package com.mtx.rdp.writer.ods;

import com.mtx.rdp.writer.doris.DorisOdsIndexRecord;
import com.mtx.rdp.writer.doris.DorisWriteOutcome;

/**
 * 发布一条 ODS 索引。实现不得在结果未知后自行更换标签。
 */
@FunctionalInterface
public interface OdsIndexPublisher {

    DorisWriteOutcome publish(DorisOdsIndexRecord record);
}
