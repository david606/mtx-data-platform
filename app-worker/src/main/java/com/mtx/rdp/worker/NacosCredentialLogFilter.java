package com.mtx.rdp.worker;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;

/**
 * 只拒绝含口令或访问令牌的 Nacos 客户端日志，保留其他 INFO。
 */
public class NacosCredentialLogFilter extends Filter<ILoggingEvent> {

    /**
     * 丢弃含初始化参数、口令或访问令牌的日志。
     * 其他消息保持中立，Nacos 的 INFO 继续输出。
     */
    @Override
    public FilterReply decide(ILoggingEvent event) {
        String message = event.getFormattedMessage();
        if (message == null) {
            return FilterReply.NEUTRAL;
        }
        if (message.contains("Nacos client key init properties")
                || message.contains("Nacos client all init properties")
                || message.contains("password=")
                || message.contains("accessToken=")) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }
}
