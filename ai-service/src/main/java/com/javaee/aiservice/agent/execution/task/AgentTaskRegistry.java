package com.javaee.aiservice.agent.execution.task;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

/**
 * 任务运行注册表：保留最近一段时间（7 天）的 Agent 任务执行快照，
 * 支持按 traceId 查询、按 userId 列出、按审批 token 反查、取消标记等操作。
 * 单存储设计：注入 RedisTemplate 时以 Redis 为唯一事实源（无内存镜像，避免双写失同步）；
 * RedisTemplate 为 null（测试/无 Redis 环境）时退化为进程内内存存储。
 * <p>
 * 执行中的任务每走一步就更新快照，同时持有一个会过期的运行租约。进程挂掉后没人续租，
 * 租约到期，快照的状态从 running 变成 interrupted，任务就可以从断点接着跑。
 */
@Component
public class AgentTaskRegistry {

    /** 正在执行 */
    public static final String RUNNING = "running";
    /** 快照停在 running，但执行它的进程已经不在了 */
    public static final String INTERRUPTED = "interrupted";

    private static final Logger log = LoggerFactory.getLogger(AgentTaskRegistry.class);
    private static final int MAX_TASKS = 200;
    private static final long TASK_TTL_DAYS = 7L;
    private static final String TASK_KEY_PREFIX = "agent:task:";
    private static final String TASK_ALL_ZSET = "agent:tasks:all";
    private static final String TASK_USER_ZSET_PREFIX = "agent:tasks:user:";
    private static final String TASK_TOKEN_INDEX_PREFIX = "agent:task:approval-token:";
    private static final String TASK_RUN_PREFIX = "agent:task:run:";
    private static final String TASK_CANCEL_PREFIX = "agent:task:cancel:";
    /** 运行租约时长，续期间隔是它的三分之一，偶尔一次续期失败不会丢 */
    private static final Duration RUN_LEASE = Duration.ofSeconds(30);

    /** 内存模式（redisTemplate == null）专用：快照 + 审批 token 索引 + 淘汰队列 */
    private final ConcurrentMap<String, Map<String, Object>> tasks = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> tokenToTraceId = new ConcurrentHashMap<>();
    private final java.util.Deque<String> evictionOrder = new ConcurrentLinkedDeque<>();
    private final Set<String> cancelRequests = ConcurrentHashMap.newKeySet();

    /** 本进程正在执行的任务 */
    private final Set<String> activeRuns = ConcurrentHashMap.newKeySet();

    private final RedisTemplate<String, Object> redisTemplate;
    private final boolean redisMode;
    private final Duration runLease;

    @Autowired(required = false)
    public AgentTaskRegistry(RedisTemplate<String, Object> redisTemplate) {
        this(redisTemplate, RUN_LEASE);
    }

    AgentTaskRegistry(RedisTemplate<String, Object> redisTemplate, Duration runLease) {
        this.redisTemplate = redisTemplate;
        this.redisMode = redisTemplate != null;
        this.runLease = runLease;
    }

    /**
     * 抢占任务的执行权，同一个任务同时只有一处在跑。用完必须 {@link #releaseRun}。
     */
    public boolean acquireRun(String traceId) {
        if (!activeRuns.add(traceId)) {
            return false;
        }
        boolean acquired = false;
        try {
            acquired = !redisMode || Boolean.TRUE.equals(redisTemplate.opsForValue()
                    .setIfAbsent(TASK_RUN_PREFIX + traceId, System.currentTimeMillis(), runLease));
            return acquired;
        } finally {
            if (!acquired) {
                activeRuns.remove(traceId);
            }
        }
    }

    /**
     * 同 {@link #acquireRun}，但会等旧租约到期。给消息重投用：旧进程刚挂掉时它的租约还在，
     * 等满一个租约周期仍拿不到，说明任务确实还在别处执行。
     */
    public boolean awaitRun(String traceId) {
        long deadline = System.nanoTime() + runLease.plusSeconds(1).toNanos();
        while (!acquireRun(traceId)) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /** 与 {@link #renewRunLeases} 互斥，否则续期可能把刚释放的租约又写回去 */
    public synchronized void releaseRun(String traceId) {
        activeRuns.remove(traceId);
        if (!redisMode) {
            cancelRequests.remove(traceId);
            return;
        }
        try {
            redisTemplate.delete(List.of(TASK_RUN_PREFIX + traceId, TASK_CANCEL_PREFIX + traceId));
        } catch (RuntimeException e) {
            log.warn("释放运行租约失败，等它自动到期: traceId={}", traceId, e);
        }
    }

    @Scheduled(fixedDelay = 10_000)
    public synchronized void renewRunLeases() {
        if (!redisMode) {
            return;
        }
        for (String traceId : activeRuns) {
            String key = TASK_RUN_PREFIX + traceId;
            try {
                if (!Boolean.TRUE.equals(redisTemplate.expire(key, runLease))) {
                    // 机器休眠之类的停顿会让租约提前过期，任务还在跑就补回来
                    redisTemplate.opsForValue().setIfAbsent(key, System.currentTimeMillis(), runLease);
                }
            } catch (RuntimeException e) {
                log.warn("续期运行租约失败: traceId={}", traceId, e);
            }
        }
    }

    private boolean isRunning(String traceId) {
        return activeRuns.contains(traceId)
                || (redisMode && Boolean.TRUE.equals(redisTemplate.hasKey(TASK_RUN_PREFIX + traceId)));
    }

    private Map<String, Object> withLiveStatus(String traceId, Map<String, Object> snapshot) {
        if (!RUNNING.equals(snapshot.get("status")) || isRunning(traceId)) {
            return snapshot;
        }
        Map<String, Object> interrupted = new LinkedHashMap<>(snapshot);
        interrupted.put("status", INTERRUPTED);
        return interrupted;
    }

    public void save(String traceId, Map<String, Object> snapshot) {
        if (traceId == null || snapshot == null) {
            return;
        }
        Map<String, Object> stored = new LinkedHashMap<>(snapshot);
        stored.putIfAbsent("traceId", traceId);
        stored.putIfAbsent("savedAt", System.currentTimeMillis());
        if (redisMode) {
            persist(traceId, stored);
            indexApprovalToken(traceId, stored);
        } else {
            tasks.put(traceId, stored);
            indexApprovalTokenMemory(traceId, stored);
            // 同一个任务会存很多次，只留最近一次的位置，否则没几个任务就把名额占满
            evictionOrder.remove(traceId);
            evictionOrder.addLast(traceId);
            while (evictionOrder.size() > MAX_TASKS) {
                String oldest = evictionOrder.pollFirst();
                if (oldest != null) {
                    Map<String, Object> removed = tasks.remove(oldest);
                    removeTokenIndexMemory(oldest, removed);
                }
            }
        }
    }

    public Map<String, Object> get(String traceId) {
        Map<String, Object> snapshot = redisMode ? load(traceId) : tasks.getOrDefault(traceId, Collections.emptyMap());
        return withLiveStatus(traceId, snapshot);
    }

    public Map<String, Object> findByApprovalToken(String token) {
        if (token == null || token.isBlank()) {
            return Collections.emptyMap();
        }
        if (redisMode) {
            Object indexed = redisTemplate.opsForValue().get(TASK_TOKEN_INDEX_PREFIX + token);
            if (indexed != null) {
                Map<String, Object> snapshot = load(String.valueOf(indexed));
                if (matchesToken(snapshot, token)) {
                    return snapshot;
                }
            }
            // 索引未命中时线性扫描兜底（兼容索引建立前的存量快照）
            for (Map<String, Object> snapshot : listAll()) {
                if (matchesToken(snapshot, token)) {
                    return snapshot;
                }
            }
            return Collections.emptyMap();
        }
        String indexedTraceId = tokenToTraceId.get(token);
        if (indexedTraceId != null) {
            Map<String, Object> snapshot = tasks.get(indexedTraceId);
            if (matchesToken(snapshot, token)) {
                return snapshot;
            }
        }
        for (Map<String, Object> snapshot : tasks.values()) {
            if (matchesToken(snapshot, token)) {
                return snapshot;
            }
        }
        return Collections.emptyMap();
    }

    public List<Map<String, Object>> listByUser(String userId) {
        if (userId == null) {
            return List.of();
        }
        if (redisMode) {
            return listFromRedis(TASK_USER_ZSET_PREFIX + userId);
        }
        List<Map<String, Object>> matched = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : tasks.entrySet()) {
            if (userId.equals(entry.getValue().get("userId"))) {
                matched.add(withLiveStatus(entry.getKey(), entry.getValue()));
            }
        }
        matched.sort((a, b) -> Long.compare(asLong(b.get("savedAt")), asLong(a.get("savedAt"))));
        return matched;
    }

    /**
     * 取消任务。正在执行的只留下取消标记，由执行它的那一处在下一步之前停下并写入最终状态；
     * 没在执行的（等待用户、已中断）直接改快照。
     */
    public boolean cancel(String traceId) {
        Map<String, Object> snapshot = get(traceId);
        if (snapshot.isEmpty()) {
            return false;
        }
        Object status = snapshot.get("status");
        if ("success".equals(status) || "cancelled".equals(status) || "error".equals(status)) {
            return false;
        }
        requestCancel(traceId);
        if (RUNNING.equals(status)) {
            return true;
        }
        Map<String, Object> cancelled = new LinkedHashMap<>(snapshot);
        cancelled.put("status", "cancelled");
        cancelled.put("cancelledAt", System.currentTimeMillis());
        if (redisMode) {
            persist(traceId, cancelled);
        } else {
            tasks.put(traceId, cancelled);
        }
        return true;
    }

    /** 标记单独存：执行中的快照每步都会重写，写在快照里会被覆盖掉 */
    private void requestCancel(String traceId) {
        if (redisMode) {
            redisTemplate.opsForValue().set(TASK_CANCEL_PREFIX + traceId, System.currentTimeMillis(),
                    TASK_TTL_DAYS, TimeUnit.DAYS);
        } else {
            cancelRequests.add(traceId);
        }
    }

    public boolean isCancelled(String traceId) {
        return redisMode
                ? Boolean.TRUE.equals(redisTemplate.hasKey(TASK_CANCEL_PREFIX + traceId))
                : cancelRequests.contains(traceId);
    }

    /**
     * 列出全部任务（按 savedAt 倒序）。供管理员/调试使用。
     */
    public List<Map<String, Object>> listAll() {
        if (redisMode) {
            return listFromRedis(TASK_ALL_ZSET);
        }
        List<Map<String, Object>> all = new ArrayList<>();
        tasks.forEach((traceId, snapshot) -> all.add(withLiveStatus(traceId, snapshot)));
        all.sort((a, b) -> Long.compare(asLong(b.get("savedAt")), asLong(a.get("savedAt"))));
        return all;
    }

    /**
     * 删除指定任务快照。正在执行的不能删：下一步又会把快照写回来，要先取消。
     */
    public boolean delete(String traceId) {
        if (traceId != null && isRunning(traceId)) {
            throw new AgentRunInProgressException(traceId);
        }
        if (redisMode) {
            return deletePersisted(traceId);
        }
        Map<String, Object> removed = tasks.remove(traceId);
        cancelRequests.remove(traceId);
        removeTokenIndexMemory(traceId, removed);
        evictionOrder.remove(traceId);
        return removed != null;
    }

    private void persist(String traceId, Map<String, Object> snapshot) {
        String key = TASK_KEY_PREFIX + traceId;
        long score = asLong(snapshot.get("savedAt"));
        redisTemplate.opsForValue().set(key, snapshot, TASK_TTL_DAYS, TimeUnit.DAYS);
        redisTemplate.opsForZSet().add(TASK_ALL_ZSET, traceId, score);
        Object userId = snapshot.get("userId");
        if (userId != null) {
            redisTemplate.opsForZSet().add(TASK_USER_ZSET_PREFIX + userId, traceId, score);
        }
    }

    private void indexApprovalToken(String traceId, Map<String, Object> snapshot) {
        String token = approvalTokenOf(snapshot);
        if (token != null) {
            redisTemplate.opsForValue().set(TASK_TOKEN_INDEX_PREFIX + token, traceId, TASK_TTL_DAYS, TimeUnit.DAYS);
        }
    }

    private void indexApprovalTokenMemory(String traceId, Map<String, Object> snapshot) {
        String token = approvalTokenOf(snapshot);
        if (token != null) {
            tokenToTraceId.put(token, traceId);
        }
    }

    private void removeTokenIndexMemory(String traceId, Map<String, Object> snapshot) {
        String token = approvalTokenOf(snapshot);
        if (token != null && traceId.equals(tokenToTraceId.get(token))) {
            tokenToTraceId.remove(token);
        }
    }

    private static String approvalTokenOf(Map<String, Object> snapshot) {
        Object pending = snapshot.get("pendingApproval");
        if (pending instanceof Map<?, ?> map && map.get("agentApprovalToken") != null) {
            return String.valueOf(map.get("agentApprovalToken"));
        }
        return null;
    }

    private static boolean matchesToken(Map<String, Object> snapshot, String token) {
        if (snapshot == null || snapshot.isEmpty()) {
            return false;
        }
        Object pending = snapshot.get("pendingApproval");
        return pending instanceof Map<?, ?> map && token.equals(String.valueOf(map.get("agentApprovalToken")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> load(String traceId) {
        if (traceId == null) {
            return Collections.emptyMap();
        }
        Object stored = redisTemplate.opsForValue().get(TASK_KEY_PREFIX + traceId);
        if (stored instanceof Map<?, ?> map) {
            return new LinkedHashMap<>((Map<String, Object>) map);
        }
        return Collections.emptyMap();
    }

    private List<Map<String, Object>> listFromRedis(String zsetKey) {
        Set<Object> ids = redisTemplate.opsForZSet().reverseRange(zsetKey, 0, MAX_TASKS - 1);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> snapshots = new ArrayList<>();
        for (Object id : ids) {
            String traceId = String.valueOf(id);
            Map<String, Object> item = load(traceId);
            if (!item.isEmpty()) {
                snapshots.add(withLiveStatus(traceId, item));
            }
        }
        snapshots.sort((a, b) -> Long.compare(asLong(b.get("savedAt")), asLong(a.get("savedAt"))));
        return snapshots;
    }

    private boolean deletePersisted(String traceId) {
        if (traceId == null) {
            return false;
        }
        Map<String, Object> snapshot = load(traceId);
        redisTemplate.delete(TASK_KEY_PREFIX + traceId);
        redisTemplate.delete(TASK_CANCEL_PREFIX + traceId);
        redisTemplate.opsForZSet().remove(TASK_ALL_ZSET, traceId);
        Object userId = snapshot.get("userId");
        if (userId != null) {
            redisTemplate.opsForZSet().remove(TASK_USER_ZSET_PREFIX + userId, traceId);
        }
        String token = approvalTokenOf(snapshot);
        if (token != null) {
            redisTemplate.delete(TASK_TOKEN_INDEX_PREFIX + token);
        }
        return true;
    }

    private long asLong(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(value.toString());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
