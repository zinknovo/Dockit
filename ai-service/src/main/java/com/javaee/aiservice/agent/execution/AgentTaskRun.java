package com.javaee.aiservice.agent.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.javaee.aiservice.agent.execution.model.AgentExecutionRequest;
import com.javaee.aiservice.agent.execution.model.AgentPlanStep;
import com.javaee.aiservice.agent.execution.model.AgentStepStatus;
import com.javaee.aiservice.agent.execution.model.AgentToolResult;
import com.javaee.aiservice.agent.execution.reflection.AgentReflection;
import com.javaee.aiservice.agent.execution.task.AgentTaskRegistry;
import com.javaee.aiservice.agent.execution.tool.AgentToolSupport;
import com.javaee.common.utils.MapUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 一次任务运行的全部可变状态，以及它和任务快照之间的互相转换。
 * 执行器每跨过一个步骤边界就把它存成快照；进程中断后从快照还原，接着往下跑。
 */
final class AgentTaskRun {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    final String traceId;
    final String userId;
    final String conversationId;
    final Map<String, Object> context;
    final List<AgentPlanStep> plan = new ArrayList<>();
    final List<AgentToolResult> toolResults = new ArrayList<>();
    final List<AgentReflection> reflections = new ArrayList<>();
    final List<Map<String, Object>> timeline = new ArrayList<>();
    final Set<String> executedSignatures = new LinkedHashSet<>();

    /** 本次执行的请求参数。随快照一起存，中断后按同样的参数接着跑 */
    AgentExecutionRequest request;
    int iterations;
    int toolCallCount;
    boolean requiresAction;
    String stoppedReason = "completed";
    /** 本轮步骤已经跑完，或因出错提前收尾：恢复时直接进入反思，不再执行剩下的步骤 */
    boolean stepsDone;

    AgentTaskRun(String traceId, String userId, String conversationId, Map<String, Object> context) {
        this.traceId = traceId;
        this.userId = userId;
        this.conversationId = conversationId;
        this.context = context;
    }

    /**
     * 从快照还原。Redis 读回来的是 Map 和 List，这里逐项转回原来的类型。
     */
    @SuppressWarnings("unchecked")
    static AgentTaskRun restore(String traceId, String userId, Map<String, Object> snapshot) {
        Map<String, Object> context = snapshot.get("context") instanceof Map<?, ?> raw
                ? MapUtils.toStringObjectMap(raw)
                : new HashMap<>();
        AgentTaskRun run = new AgentTaskRun(traceId, userId,
                AgentToolSupport.asString(snapshot.get("conversationId")), context);
        run.plan.addAll(convertAll(snapshot.get("plan"), AgentPlanStep.class));
        run.toolResults.addAll(convertAll(snapshot.get("toolResults"), AgentToolResult.class));
        run.reflections.addAll(convertAll(snapshot.get("reflections"), AgentReflection.class));
        if (snapshot.get("timeline") instanceof List<?> events) {
            run.timeline.addAll((List<Map<String, Object>>) events);
        }
        run.iterations = AgentToolSupport.intValue(snapshot.get("iterations"), 0);
        run.toolCallCount = AgentToolSupport.intValue(snapshot.get("toolCallCount"), 0);
        if (snapshot.get("resume") instanceof Map<?, ?> resume) {
            run.request = convert(resume.get("request"), AgentExecutionRequest.class);
            run.stoppedReason = AgentToolSupport.asString(resume.get("stoppedReason"));
            run.stepsDone = AgentToolSupport.booleanValue(resume.get("stepsDone"));
        }
        return run;
    }

    /**
     * 执行中的快照。resume 里是只有恢复才用得上的字段，其余字段和最终结果同名。
     */
    Map<String, Object> progressSnapshot() {
        Map<String, Object> resume = new LinkedHashMap<>();
        resume.put("request", request);
        resume.put("stoppedReason", stoppedReason);
        resume.put("stepsDone", stepsDone);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("status", AgentTaskRegistry.RUNNING);
        snapshot.put("traceId", traceId);
        snapshot.put("conversationId", conversationId);
        snapshot.put("userId", userId);
        snapshot.put("task", request.getTask());
        snapshot.put("plan", new ArrayList<>(plan));
        snapshot.put("toolResults", new ArrayList<>(toolResults));
        snapshot.put("reflections", new ArrayList<>(reflections));
        snapshot.put("timeline", new ArrayList<>(timeline));
        snapshot.put("context", new HashMap<>(context));
        snapshot.put("iterations", iterations);
        snapshot.put("toolCallCount", toolCallCount);
        snapshot.put("resume", resume);
        return snapshot;
    }

    /**
     * 把跑完的步骤记为已执行：恢复后若又规划出同样的调用，按重复跳过，和没中断时一致。
     */
    void rememberFinishedSteps() {
        for (AgentPlanStep step : plan) {
            if (AgentStepStatus.isTerminal(step.getStatus())) {
                executedSignatures.add(signatureOf(step));
            }
        }
    }

    /**
     * 判重用的调用签名。参数按键排序：从快照还原后键的顺序会变，不排序同一个调用就认不出来。
     */
    static String signatureOf(AgentPlanStep step) {
        return step.getToolName() + ":" + AgentToolSupport.safeJson(new TreeMap<>(step.getParams()));
    }

    private static <T> List<T> convertAll(Object raw, Class<T> type) {
        List<T> items = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                items.add(convert(item, type));
            }
        }
        return items;
    }

    private static <T> T convert(Object raw, Class<T> type) {
        return type.isInstance(raw) ? type.cast(raw) : MAPPER.convertValue(raw, type);
    }
}
