package com.javaee.aiservice.conversation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.*;

/**
 * 对话管理器
 * 管理对话生命周期和消息历史
 * 支持多轮对话和上下文管理
 *
 * <p>一个对话在 Redis 里占两个 key，另有一个按用户的索引：
 * <ul>
 *   <li>{@code conv:{id}}：Hash，userId / createdAt / updatedAt</li>
 *   <li>{@code conv:{id}:messages}：List，RPUSH 追加、LTRIM 只留最近 maxMessages 条。
 *       每条命令各自原子，同一对话并发写不会互相覆盖</li>
 *   <li>{@code conv:user:{userId}}：ZSet，member 是对话 id，score 是最近活动时间，
 *       列对话不用扫全部 conv:*</li>
 * </ul>
 */
@Component
public class ConversationManager {

    private static final Logger log = LoggerFactory.getLogger(ConversationManager.class);
    private static final String CONVERSATION_PREFIX = "conv:";
    private static final String MESSAGES_SUFFIX = ":messages";
    private static final String USER_INDEX_PREFIX = "conv:user:";

    private final RedisTemplate<String, Object> redisTemplate;

    @Autowired
    public ConversationManager(RedisTemplate<String, Object> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Value("${ai.conversation.max-messages:100}")
    private int maxMessages;

    @Value("${ai.conversation.expiry-hours:24}")
    private int expiryHours;

    private Clock clock = Clock.systemDefaultZone();

    /**
     * 创建新对话
     * @param userId 用户ID
     * @return 对话ID
     */
    public String createConversation(String userId) {
        String conversationId = UUID.randomUUID().toString();
        String key = CONVERSATION_PREFIX + conversationId;
        long now = clock.millis();

        Map<String, Object> conversation = new HashMap<>();
        conversation.put("userId", userId);
        conversation.put("createdAt", now);
        conversation.put("updatedAt", now);

        redisTemplate.opsForHash().putAll(key, conversation);
        redisTemplate.expire(key, ttl());
        indexForUser(userId, conversationId, now);

        log.info("创建新对话: userId={}, conversationId={}", userId, conversationId);
        return conversationId;
    }

    /**
     * 添加消息到对话
     * @param conversationId 对话ID
     * @param userMessage 用户消息
     * @param assistantMessage 助手消息
     */
    public void addMessage(String conversationId, String userMessage, String assistantMessage) {
        String key = CONVERSATION_PREFIX + conversationId;
        String messagesKey = key + MESSAGES_SUFFIX;
        long now = clock.millis();

        Long length = redisTemplate.opsForList().rightPushAll(messagesKey,
                List.<Object>of("User: " + userMessage, "Assistant: " + assistantMessage));
        redisTemplate.opsForList().trim(messagesKey, -maxMessages, -1);
        redisTemplate.expire(messagesKey, ttl());
        redisTemplate.opsForHash().put(key, "updatedAt", now);
        redisTemplate.expire(key, ttl());
        Object owner = redisTemplate.opsForHash().get(key, "userId");
        if (owner != null) {
            indexForUser(String.valueOf(owner), conversationId, now);
        }

        log.debug("添加消息到对话: conversationId={}, messageCount={}",
                conversationId, length == null ? null : Math.min(length, maxMessages));
    }

    /**
     * 获取对话历史
     * @param conversationId 对话ID
     * @return 消息列表
     */
    public List<String> getConversationHistory(String conversationId) {
        List<Object> messages = redisTemplate.opsForList().range(CONVERSATION_PREFIX + conversationId + MESSAGES_SUFFIX, 0, -1);
        if (messages == null) {
            return Collections.emptyList();
        }
        return messages.stream().map(String::valueOf).toList();
    }

    /**
     * 删除对话
     * @param conversationId 对话ID
     */
    public void deleteConversation(String conversationId) {
        String key = CONVERSATION_PREFIX + conversationId;
        Object owner = redisTemplate.opsForHash().get(key, "userId");
        redisTemplate.delete(List.of(key, key + MESSAGES_SUFFIX));
        if (owner != null) {
            redisTemplate.opsForZSet().remove(USER_INDEX_PREFIX + owner, conversationId);
        }
        log.info("删除对话: conversationId={}", conversationId);
    }

    public void addMessageForUser(String conversationId, String userId, String userMessage, String assistantMessage) {
        assertOwner(conversationId, userId);
        addMessage(conversationId, userMessage, assistantMessage);
    }

    public List<String> getConversationHistoryForUser(String conversationId, String userId) {
        assertOwner(conversationId, userId);
        return getConversationHistory(conversationId);
    }

    public void deleteConversationForUser(String conversationId, String userId) {
        assertOwner(conversationId, userId);
        deleteConversation(conversationId);
    }

    public void assertOwner(String conversationId, String userId) {
        if (conversationId == null || conversationId.isBlank()) {
            throw new IllegalArgumentException("对话ID不能为空");
        }
        String key = CONVERSATION_PREFIX + conversationId;
        Object owner = redisTemplate.opsForHash().get(key, "userId");
        if (owner == null) {
            throw new IllegalArgumentException("对话不存在");
        }
        if (!String.valueOf(owner).equals(userId)) {
            throw new SecurityException("无权访问该对话");
        }
    }

    /**
     * 获取用户的所有对话，最近有活动的排在前面
     * @param userId 用户ID
     * @return 对话ID列表
     */
    public List<String> getUserConversations(String userId) {
        try {
            String indexKey = USER_INDEX_PREFIX + userId;
            Set<Object> ids = redisTemplate.opsForZSet().reverseRange(indexKey, 0, -1);
            if (ids == null || ids.isEmpty()) {
                return Collections.emptyList();
            }
            List<String> conversationIds = new ArrayList<>();
            for (Object id : ids) {
                String conversationId = String.valueOf(id);
                if (Boolean.TRUE.equals(redisTemplate.hasKey(CONVERSATION_PREFIX + conversationId))) {
                    conversationIds.add(conversationId);
                } else {
                    // 对话本身已过期，索引里顺手摘掉
                    redisTemplate.opsForZSet().remove(indexKey, conversationId);
                }
            }
            return conversationIds;
        } catch (Exception e) {
            log.warn("获取用户对话列表失败", e);
            return Collections.emptyList();
        }
    }

    /**
     * 获取对话信息
     * @param conversationId 对话ID
     * @return 对话信息
     */
    public Map<String, Object> getConversationInfo(String conversationId) {
        String key = CONVERSATION_PREFIX + conversationId;
        Map<Object, Object> hash = redisTemplate.opsForHash().entries(key);

        Map<String, Object> info = new HashMap<>();
        for (Map.Entry<Object, Object> entry : hash.entrySet()) {
            info.put(entry.getKey().toString(), entry.getValue());
        }
        return info;
    }

    private void indexForUser(String userId, String conversationId, long activityAt) {
        String indexKey = USER_INDEX_PREFIX + userId;
        redisTemplate.opsForZSet().add(indexKey, conversationId, activityAt);
        redisTemplate.expire(indexKey, ttl());
    }

    private Duration ttl() {
        return Duration.ofHours(expiryHours);
    }
}
