package com.javaee.aiservice.async;

import com.javaee.aiservice.agent.ChatService;
import com.javaee.aiservice.agent.execution.AgentExecutionService;
import com.javaee.aiservice.agent.execution.model.AgentExecutionRequest;
import com.javaee.aiservice.agent.execution.task.AgentRunInProgressException;
import com.javaee.aiservice.service.AIService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

class AsyncAIJobListenerTest {

    @Test
    void handleModelJobExecutesAgentRequestAndStoresResult() {
        AsyncAIJobListener listener = new AsyncAIJobListener(null, null, null, null);
        AsyncAIJobService asyncAIJobService = mock(AsyncAIJobService.class);
        AIService aiService = mock(AIService.class);
        ChatService chatService = mock(ChatService.class);
        AgentExecutionService agentExecutionService = mock(AgentExecutionService.class);

        doAnswer(invocation -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo("user-1");
            return Map.of("status", "success", "answer", "done");
        }).when(agentExecutionService).executeOnce(eq("job-1"), any(AgentExecutionRequest.class));

        ReflectionTestUtils.setField(listener, "asyncAIJobService", asyncAIJobService);
        ReflectionTestUtils.setField(listener, "aiService", aiService);
        ReflectionTestUtils.setField(listener, "chatService", chatService);
        ReflectionTestUtils.setField(listener, "agentExecutionService", agentExecutionService);

        AsyncAIJobMessage message = new AsyncAIJobMessage();
        message.setJobId("job-1");
        message.setType("agent");
        message.setModel("glm-5.3");
        message.setUserId("user-1");
        message.setPayload(Map.of(
                "task", "总结当前文档",
                "conversationId", "conv-1",
                "context", Map.of("documentId", "doc-1")
        ));

        listener.handleModelJob(message);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        ArgumentCaptor<AgentExecutionRequest> requestCaptor = ArgumentCaptor.forClass(AgentExecutionRequest.class);
        verify(agentExecutionService).executeOnce(eq("job-1"), requestCaptor.capture());
        AgentExecutionRequest request = requestCaptor.getValue();
        assertThat(request.getTask()).isEqualTo("总结当前文档");
        assertThat(request.getModel()).isEqualTo("glm-5.3");
        assertThat(request.getUserId()).isEqualTo("user-1");
        assertThat(request.getConversationId()).isEqualTo("conv-1");
        assertThat(request.getContext()).containsEntry("documentId", "doc-1");
        verify(asyncAIJobService).markRunning("job-1");
        verify(asyncAIJobService).markSuccess("job-1", Map.of("status", "success", "answer", "done"));
    }

    @Test
    void redeliveryOfAJobThatIsStillRunningDoesNotTouchItsResult() {
        AsyncAIJobService jobs = mock(AsyncAIJobService.class);
        AgentExecutionService agent = mock(AgentExecutionService.class);
        when(agent.executeOnce(any(), any())).thenThrow(new AgentRunInProgressException("job-1"));
        AsyncAIJobMessage message = new AsyncAIJobMessage();
        message.setJobId("job-1");
        message.setType("agent");
        message.setUserId("user-1");
        message.setPayload(Map.of("task", "总结当前文档"));

        new AsyncAIJobListener(jobs, mock(AIService.class), mock(ChatService.class), agent).handleModelJob(message);

        verify(jobs, never()).markFailed(any(), any());
        verify(jobs, never()).markSuccess(any(), any());
    }
}
