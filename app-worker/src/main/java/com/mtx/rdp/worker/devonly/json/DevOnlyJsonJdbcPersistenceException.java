package com.mtx.rdp.worker.devonly.json;

/**
 * JDBC 登记或执行事务中断。不触发 Pipeline 内重试。
 */
public final class DevOnlyJsonJdbcPersistenceException extends RuntimeException {

    private final boolean connectionReusable;

    private final boolean commitUnknown;

    public DevOnlyJsonJdbcPersistenceException(String message, boolean connectionReusable, boolean commitUnknown) {
        super(message);
        this.connectionReusable = connectionReusable;
        this.commitUnknown = commitUnknown;
    }

    public boolean connectionReusable() {
        return connectionReusable;
    }

    public boolean commitUnknown() {
        return commitUnknown;
    }
}