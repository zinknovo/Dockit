package com.javaee.aiservice.agent.execution;

import com.javaee.aiservice.agent.ChatService;
import com.javaee.aiservice.agent.execution.approval.AgentApprovalService;
import com.javaee.aiservice.agent.execution.model.AgentExecutionRequest;
import com.javaee.aiservice.agent.execution.model.AgentPlanStep;
import com.javaee.aiservice.agent.execution.reflection.AgentReflection;
import com.javaee.aiservice.agent.execution.reflection.AgentReflectionService;
import com.javaee.aiservice.agent.execution.task.AgentRunInProgressException;
import com.javaee.aiservice.agent.execution.task.AgentTaskRegistry;
import com.javaee.aiservice.agent.execution.tool.AgentToolRegistry;
import com.javaee.aiservice.client.DocumentServiceClient;
import com.javaee.aiservice.conversation.ContextManager;
import com.javaee.aiservice.conversation.ConversationManager;
import com.javaee.aiservice.internal.InternalService;
import com.javaee.aiservice.rag.KnowledgeQueryService;
import com.javaee.aiservice.security.RequestUserContext;
import com.javaee.aiservice.service.AIService;
import com.javaee.aiservice.service.FileDeleteService;
import com.javaee.aiservice.service.FileDownloadService;
import com.javaee.aiservice.service.FileVersionService;
import com.javaee.aiservice.service.RecycleBinService;
import com.javaee.aiservice.skills.SkillExecutorService;
import com.javaee.aiservice.support.JsonRedisFake;
import com.javaee.aiservice.vo.FileDeleteVO;
import com.javaee.aiservice.vo.FileRestoreVO;
import com.javaee.aiservice.vo.FileVersionVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 执行中途进程没了，任务能从断点接着跑。
 * 用抛 Error 模拟进程被杀：执行器只兜 Exception，Error 直接穿出去，快照停在最后一次保存的样子。
 * 每次「重启」都换一个新的执行器和注册表，只有 Redis 里的数据留下来。
 */
class AgentTaskResumeTest {

    private static final class ProcessKilled extends Error {
    }

    private final RedisTemplate<String, Object> redis = new JsonRedisFake().template();
    private final ChatService chat = mock(ChatService.class);
    private final FileDeleteService files = mock(FileDeleteService.class);
    private final FileVersionService versions = mock(FileVersionService.class);
    private final AgentReflectionService reflections = mock(AgentReflectionService.class);
    private final RequestUserContext user = mock(RequestUserContext.class);

    /** direct-answer 步骤实际问过模型的问题，按先后顺序 */
    private final List<String> asked = new ArrayList<>();
    private String plan;
    private Consumer<String> whenAsked = question -> { };

    @BeforeEach
    void setUp() {
        when(user.getRequiredUserId()).thenReturn("user-1");
        when(user.getCurrentRole()).thenReturn("USER");
        when(chat.callChatApiWithModelCode(any(), any())).thenAnswer(invocation -> {
            String prompt = invocation.getArgument(0);
            if (prompt.contains("你是Dockit的任务规划器")) {
                return plan;
            }
            if (prompt.contains("补充规划")) {
                return "[]";
            }
            if (prompt.contains("你是Dockit Agent，请根据任务")) {
                return "最终回复";
            }
            asked.add(prompt);
            whenAsked.accept(prompt);
            return "答:" + prompt;
        });
    }

    @Test
    void anInterruptedRunContinuesFromTheStepItDiedOn() {
        plan = questions("一", "二", "三");
        dieOnceOn("三");
        assertThatThrownBy(() -> restarted().execute(request("依次回答"))).isInstanceOf(ProcessKilled.class);

        Map<String, Object> left = onlyTask();
        assertThat(left).containsEntry("status", "interrupted").containsEntry("toolCallCount", 2);

        Map<String, Object> result = restarted().execute(continuing(left));

        assertThat(asked).containsExactly("一", "二", "三", "三");
        assertThat(result).containsEntry("status", "success")
                .containsEntry("traceId", left.get("traceId"))
                .containsEntry("task", "依次回答")
                .containsEntry("toolCallCount", 3)
                .containsEntry("answer", "答:三");
        assertThat((List<?>) result.get("toolResults")).hasSize(3);
        assertThat(onlyTask()).containsEntry("status", "success");
    }

    @Test
    void anInterruptedDeleteIsNotRepeatedUntilTheUserConfirms() {
        plan = """
                [{"id":"del","description":"删除","toolName":"file-delete","params":{"objectName":"a.txt","bucketName":"b"}},
                 {"id":"say","description":"告知","toolName":"direct-answer","params":{"question":"删完了"},"dependsOn":["del"]}]
                """;
        when(files.deleteFile(any(), any())).thenThrow(new ProcessKilled())
                .thenReturn(new FileDeleteVO("deleted", null, null, null, "删除成功"));
        assertThatThrownBy(() -> restarted().execute(request("清理旧文件"))).isInstanceOf(ProcessKilled.class);

        Map<String, Object> waiting = restarted().execute(continuing(onlyTask()));

        assertThat(waiting).containsEntry("status", "action_required");
        assertThat(pendingApproval(waiting).get("message").toString()).contains("服务中断");
        verify(files, times(1)).deleteFile(any(), any());

        Map<String, Object> result = restarted().confirmApproval(confirming(waiting));

        assertThat(result).containsEntry("status", "success");
        verify(files, times(2)).deleteFile(any(), any());
        assertThat(asked).containsExactly("删完了");
    }

    @Test
    void anApprovedStepThatWasInterruptedNeedsAFreshApproval() {
        plan = """
                [{"id":"restore","description":"恢复","toolName":"file-restore","params":{"recycleId":"rid-1","bucketName":"b"}}]
                """;
        when(files.restoreFile(any())).thenThrow(new ProcessKilled())
                .thenReturn(new FileRestoreVO("restored", "http://file", "b", "a.txt", "恢复成功"));
        Map<String, Object> first = restarted().execute(request("恢复文件"));
        assertThatThrownBy(() -> restarted().confirmApproval(confirming(first))).isInstanceOf(ProcessKilled.class);

        Map<String, Object> waiting = restarted().execute(continuing(onlyTask()));

        assertThat(waiting).containsEntry("status", "action_required");
        assertThat(pendingApproval(waiting).get("agentApprovalToken"))
                .isNotEqualTo(pendingApproval(first).get("agentApprovalToken"));
        verify(files, times(1)).restoreFile(any());

        assertThat(restarted().confirmApproval(confirming(waiting))).containsEntry("status", "success");
        verify(files, times(2)).restoreFile(any());
    }

    @Test
    void dyingAfterTheLastStepDoesNotRunAnyStepAgain() {
        plan = questions("一", "二");
        when(reflections.reflect(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new ProcessKilled())
                .thenReturn(reflection(true));
        AgentExecutionRequest request = request("依次回答");
        request.setReflectionEnabled(true);
        assertThatThrownBy(() -> restarted().execute(request)).isInstanceOf(ProcessKilled.class);

        Map<String, Object> result = restarted().execute(continuing(onlyTask()));

        assertThat(asked).containsExactly("一", "二");
        assertThat(result).containsEntry("status", "success").containsEntry("iterations", 1);
    }

    @Test
    void stepsAbandonedAfterAFailureStayAbandoned() {
        plan = questions("会失败", "不该再问");
        whenAsked = question -> {
            if (question.equals("会失败")) {
                throw new IllegalStateException("模型不可用");
            }
        };
        when(reflections.reflect(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new ProcessKilled())
                .thenReturn(reflection(false, "换个问法"))
                .thenReturn(reflection(true));
        AgentExecutionRequest request = request("回答问题");
        request.setReflectionEnabled(true);
        request.setAutoReplan(true);
        assertThatThrownBy(() -> restarted().execute(request)).isInstanceOf(ProcessKilled.class);

        Map<String, Object> result = restarted().execute(continuing(onlyTask()));

        assertThat(asked).contains("换个问法").doesNotContain("不该再问");
        assertThat((List<?>) result.get("reflections")).hasSize(2);
    }

    @Test
    void reflectionsFromBeforeTheInterruptionAreKept() {
        plan = questions("一");
        when(reflections.reflect(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(reflection(false, "二"))
                .thenReturn(reflection(true));
        dieOnceOn("二");
        AgentExecutionRequest request = request("回答问题");
        request.setReflectionEnabled(true);
        request.setAutoReplan(true);
        assertThatThrownBy(() -> restarted().execute(request)).isInstanceOf(ProcessKilled.class);

        Map<String, Object> result = restarted().execute(continuing(onlyTask()));

        assertThat(asked).containsExactly("一", "二", "二");
        assertThat((List<?>) result.get("reflections")).hasSize(2);
        assertThat(result).containsEntry("iterations", 2).containsEntry("stoppedReason", "completed");
    }

    @Test
    void aCallMadeBeforeTheInterruptionIsNotRepeatedByALaterPlan() {
        plan = """
                [{"id":"list","description":"看版本","toolName":"file-version-list","params":{"objectName":"a.txt","bucketName":"b"}}]
                """;
        when(versions.getVersions(any())).thenReturn(new FileVersionVO());
        AgentReflection sameCallAgain = reflection(false, "接着问");
        sameCallAgain.getRevisedPlan().addFirst(new AgentPlanStep("again", "再看版本", "file-version-list",
                new HashMap<>(Map.of("objectName", "a.txt", "bucketName", "b"))));
        when(reflections.reflect(any(), any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(new ProcessKilled())
                .thenReturn(sameCallAgain)
                .thenReturn(reflection(true));
        AgentExecutionRequest request = request("看看版本");
        request.setReflectionEnabled(true);
        request.setAutoReplan(true);
        assertThatThrownBy(() -> restarted().execute(request)).isInstanceOf(ProcessKilled.class);

        restarted().execute(continuing(onlyTask()));

        verify(versions, times(1)).getVersions(any());
        assertThat(asked).containsExactly("接着问");
    }

    @Test
    void aTaskThatIsStillRunningCannotBeContinuedOrDeleted() {
        plan = questions("一");
        List<Throwable> refused = new ArrayList<>();
        whenAsked = question -> {
            Map<String, Object> running = onlyTask();
            assertThat(running).containsEntry("status", "running");
            refused.add(catchThrowable(() -> restarted().execute(continuing(running))));
            refused.add(catchThrowable(() -> tasks().delete(running.get("traceId").toString())));
        };

        Map<String, Object> result = restarted().execute(request("回答"));

        assertThat(refused).hasSize(2).allMatch(AgentRunInProgressException.class::isInstance);
        assertThat(asked).containsExactly("一");
        assertThat(result).containsEntry("status", "success");
    }

    @Test
    void cancellingARunningTaskStopsItBeforeTheNextStep() {
        plan = questions("一", "二");
        whenAsked = question -> assertThat(tasks().cancel(onlyTask().get("traceId").toString())).isTrue();

        Map<String, Object> result = restarted().execute(request("依次回答"));

        assertThat(asked).containsExactly("一");
        assertThat(result).containsEntry("status", "cancelled");
        assertThat(onlyTask()).containsEntry("status", "cancelled");

        assertThat(restarted().execute(continuing(onlyTask()))).containsEntry("status", "cancelled");
        assertThat(asked).containsExactly("一");
    }

    @Test
    void aRedeliveredJobContinuesAndAFinishedOneIsNotRunAgain() {
        plan = questions("一", "二");
        dieOnceOn("二");
        assertThatThrownBy(() -> restarted().executeOnce("job-1", request("依次回答"))).isInstanceOf(ProcessKilled.class);

        Map<String, Object> result = restarted().executeOnce("job-1", request("依次回答"));
        Map<String, Object> again = restarted().executeOnce("job-1", request("依次回答"));

        assertThat(asked).containsExactly("一", "二", "二");
        assertThat(result).containsEntry("status", "success").containsEntry("traceId", "job-1");
        assertThat(again).containsEntry("status", "success").containsEntry("answer", "答:二");
    }

    @Test
    void anotherUserCannotContinueTheTask() {
        plan = questions("一");
        dieOnceOn("一");
        assertThatThrownBy(() -> restarted().execute(request("回答"))).isInstanceOf(ProcessKilled.class);
        Map<String, Object> left = onlyTask();

        when(user.getRequiredUserId()).thenReturn("user-2");

        assertThatThrownBy(() -> restarted().execute(continuing(left))).isInstanceOf(SecurityException.class);
        assertThat(asked).containsExactly("一");
    }

    @Test
    void aFileIsNotTouchedWhenItsProgressCannotBeSaved() {
        plan = """
                [{"id":"del","description":"删除","toolName":"file-delete","params":{"objectName":"a.txt","bucketName":"b"}}]
                """;
        AgentTaskRegistry unwritable = spy(tasks());
        doThrow(new IllegalStateException("redis down")).when(unwritable)
                .save(any(), argThat(snapshot -> snapshot.get("plan").toString().length() > 2));

        assertThatThrownBy(() -> service(unwritable).execute(request("清理旧文件")))
                .hasMessageContaining("执行进度没有存下来");

        verify(files, never()).deleteFile(any(), any());
    }

    @Test
    void aFailedStepReadBackFromRedisCanBeRetried() {
        plan = questions("一");
        whenAsked = question -> {
            whenAsked = ignored -> { };
            throw new IllegalStateException("模型不可用");
        };
        Map<String, Object> failed = restarted().execute(request("回答"));
        assertThat(failed).containsEntry("status", "error");

        Map<String, Object> retried = restarted().retryStep(failed.get("traceId").toString(), "iter-1-q1", null);

        assertThat(retried).containsEntry("status", "success");
    }

    /** 重启后的执行器：内存里什么都没有 */
    private AgentExecutionService restarted() {
        return service(tasks());
    }

    private AgentTaskRegistry tasks() {
        return new AgentTaskRegistry(redis);
    }

    private AgentExecutionService service(AgentTaskRegistry tasks) {
        ConversationManager conversations = mock(ConversationManager.class);
        when(conversations.createConversation("user-1")).thenReturn("conv-1");
        InternalService internal = mock(InternalService.class);
        when(internal.hasPermission(any(), any())).thenReturn(true);
        AgentToolRegistry tools = new AgentToolRegistry(chat, mock(AIService.class), mock(KnowledgeQueryService.class),
                mock(FileDownloadService.class), files, versions, mock(RecycleBinService.class),
                mock(DocumentServiceClient.class), mock(SkillExecutorService.class));
        return new AgentExecutionService(chat, conversations, new ContextManager(redis), internal, tools,
                new AgentApprovalService(redis), user, tasks, null, reflections);
    }

    private Map<String, Object> onlyTask() {
        List<Map<String, Object>> all = tasks().listByUser("user-1");
        assertThat(all).hasSize(1);
        return all.getFirst();
    }

    private void dieOnceOn(String question) {
        whenAsked = current -> {
            if (current.equals(question)) {
                whenAsked = ignored -> { };
                throw new ProcessKilled();
            }
        };
    }

    private static String questions(String... questions) {
        List<String> steps = new ArrayList<>();
        for (int i = 0; i < questions.length; i++) {
            steps.add("""
                    {"id":"q%d","description":"%s","toolName":"direct-answer","params":{"question":"%s"}}
                    """.formatted(i + 1, questions[i], questions[i]));
        }
        return "[" + String.join(",", steps) + "]";
    }

    private static AgentExecutionRequest request(String task) {
        AgentExecutionRequest request = new AgentExecutionRequest();
        request.setTask(task);
        request.setReflectionEnabled(false);
        request.setAutoReplan(false);
        return request;
    }

    /** 和接口收到 {} 时一样：只带 traceId，其余全是默认值 */
    private static AgentExecutionRequest continuing(Map<String, Object> task) {
        AgentExecutionRequest request = new AgentExecutionRequest();
        request.setContinueTraceId(task.get("traceId").toString());
        return request;
    }

    private static AgentExecutionRequest confirming(Map<String, Object> waiting) {
        AgentExecutionRequest request = request("确认");
        request.setApprovalToken(pendingApproval(waiting).get("agentApprovalToken").toString());
        return request;
    }

    private static Map<?, ?> pendingApproval(Map<String, Object> response) {
        return (Map<?, ?>) response.get("pendingApproval");
    }

    /** 反思结果；没完成时带上下一轮要问的问题 */
    private static AgentReflection reflection(boolean complete, String... nextQuestions) {
        AgentReflection reflection = new AgentReflection();
        reflection.setComplete(complete);
        reflection.setContinueExecution(!complete);
        for (String question : nextQuestions) {
            reflection.getRevisedPlan().add(new AgentPlanStep("next", question, "direct-answer",
                    new HashMap<>(Map.of("question", question))));
        }
        return reflection;
    }
}
