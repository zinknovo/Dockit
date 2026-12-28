package com.javaee.aiservice.async;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.javaee.aiservice.agent.ChatService;
import com.javaee.aiservice.agent.execution.AgentExecutionService;
import com.javaee.aiservice.agent.execution.model.AgentExecutionRequest;
import com.javaee.aiservice.agent.execution.task.AgentRunInProgressException;
import com.javaee.aiservice.config.AiRabbitMQConfig;
import com.javaee.aiservice.dto.AsyncChatDTO;
import com.javaee.aiservice.dto.KeywordExtractDTO;
import com.javaee.aiservice.dto.TextAnalyzeDTO;
import com.javaee.aiservice.dto.TextSummarizeDTO;
import com.javaee.aiservice.service.AIService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Consumes queued model jobs and writes results back to Redis.
 */
@Component
public class AsyncAIJobListener {

    private static final Logger log = LoggerFactory.getLogger(AsyncAIJobListener.class);

    private final ObjectMapper objectMapper = new ObjectMapper();

    private final AsyncAIJobService asyncAIJobService;

    private final AIService aiService;

    private final ChatService chatService;

    private final AgentExecutionService agentExecutionService;

    @Autowired
    public AsyncAIJobListener(AsyncAIJobService asyncAIJobService, AIService aiService, ChatService chatService, AgentExecutionService agentExecutionService) {
        this.asyncAIJobService = asyncAIJobService;
        this.aiService = aiService;
        this.chatService = chatService;
        this.agentExecutionService = agentExecutionService;
    }

    @RabbitListener(queues = AiRabbitMQConfig.AI_MODEL_REQUEST_QUEUE)
    public void handleModelJob(AsyncAIJobMessage message) {
        log.info("收到异步AI任务: jobId={}, type={}, model={}",
                message.getJobId(), message.getType(), message.getModel());

        asyncAIJobService.markRunning(message.getJobId());
        try {
            Object result = execute(message);
            asyncAIJobService.markSuccess(message.getJobId(), result);
            log.info("异步AI任务执行成功: jobId={}", message.getJobId());
        } catch (AgentRunInProgressException e) {
            log.info("任务还在别处执行，忽略重复投递，由那边写回结果: jobId={}", message.getJobId());
        } catch (Exception e) {
            log.error("异步AI任务执行失败: jobId={}", message.getJobId(), e);
            asyncAIJobService.markFailed(message.getJobId(), e.getMessage());
        }
    }

    private Object execute(AsyncAIJobMessage message) {
        String type = message.getType();
        return switch (type) {
            case "summarize" -> aiService.summarize(
                    objectMapper.convertValue(message.getPayload(), TextSummarizeDTO.class),
                    message.getModel()
            );
            case "keywords" -> aiService.extractKeywords(
                    objectMapper.convertValue(message.getPayload(), KeywordExtractDTO.class),
                    message.getModel()
            );
            case "analyze" -> aiService.analyze(
                    objectMapper.convertValue(message.getPayload(), TextAnalyzeDTO.class)
            );
            case "chat" -> executeChat(message);
            case "agent" -> executeAgent(message);
            default -> throw new IllegalArgumentException("不支持的异步AI任务类型: " + type);
        };
    }

    private String executeChat(AsyncAIJobMessage message) {
        AsyncChatDTO dto = objectMapper.convertValue(message.getPayload(), AsyncChatDTO.class);
        if (dto.getPrompt() == null || dto.getPrompt().isBlank()) {
            throw new IllegalArgumentException("prompt不能为空");
        }
        return chatService.callChatApiWithModelCode(dto.getPrompt(), message.getModel());
    }

    private Object executeAgent(AsyncAIJobMessage message) {
        AgentExecutionRequest request = objectMapper.convertValue(message.getPayload(), AgentExecutionRequest.class);
        request.setUserId(message.getUserId());
        if (message.getModel() != null && !message.getModel().isBlank()) {
            request.setModel(message.getModel());
        }
        SecurityContext previousContext = SecurityContextHolder.getContext();
        SecurityContext jobContext = SecurityContextHolder.createEmptyContext();
        jobContext.setAuthentication(new UsernamePasswordAuthenticationToken(
                message.getUserId(),
                null,
                List.of(new SimpleGrantedAuthority("ROLE_user"))
        ));
        SecurityContextHolder.setContext(jobContext);
        try {
            // 进程中途挂掉时消息会重投：jobId 就是 traceId，重投进来从断点接着跑
            return agentExecutionService.executeOnce(message.getJobId(), request);
        } finally {
            SecurityContextHolder.clearContext();
            if (previousContext != null && previousContext.getAuthentication() != null) {
                SecurityContextHolder.setContext(previousContext);
            }
        }
    }
}
