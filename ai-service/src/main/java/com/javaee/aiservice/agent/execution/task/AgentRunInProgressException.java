package com.javaee.aiservice.agent.execution.task;

import com.javaee.common.constant.ErrorCodeEnum;
import com.javaee.common.exception.BusinessException;

/**
 * 任务已经有一处在执行，不能再启动第二份。
 * 服务刚重启时旧租约还没到期，也会短暂落到这里。
 */
public class AgentRunInProgressException extends BusinessException {

    public AgentRunInProgressException(String traceId) {
        super(ErrorCodeEnum.CONFLICT.getCode(),
                "任务正在执行；如果服务刚刚重启，请半分钟后再试: " + traceId);
    }
}
