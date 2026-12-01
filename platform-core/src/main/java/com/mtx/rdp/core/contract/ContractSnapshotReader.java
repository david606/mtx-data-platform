package com.mtx.rdp.core.contract;

/**
 * 提供一次处理使用的契约快照。
 * 编排只在开始时读取一次，不在后续阶段再次调用。
 */
public interface ContractSnapshotReader {

    ContractSnapshot read();
}
