package com.javaee.aiservice.agent.execution.approval;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * Server-side approval store for destructive Agent tools.
 */
@Service
public class AgentApprovalService {

    private static final String PREFIX = "agent:approval:";

    private final RedisTemplate<String, Object> redisTemplate;

    @Autowired
    public AgentApprovalService(RedisTemplate<String, Object> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Value("${ai.agent.approval-expiry-seconds:300}")
    private long approvalExpirySeconds;

    public ApprovalChallenge createChallenge(String userId, String toolName, Map<String, Object> params) {
        String token = UUID.randomUUID().toString();
        String fingerprint = fingerprint(userId, toolName, params);
        redisTemplate.opsForValue().set(PREFIX + token, fingerprint, Duration.ofSeconds(approvalExpirySeconds));
        return new ApprovalChallenge(token, System.currentTimeMillis() + approvalExpirySeconds * 1000);
    }

    public ApprovalResult verifyAndConsumeDetailed(String token, String userId, String toolName, Map<String, Object> params) {
        if (token == null || token.isBlank()) {
            return ApprovalResult.MISSING;
        }
        // GETDEL：取出和删除是同一条命令，同一个令牌并发确认只有一个请求拿得到。
        // 参数对不上也一并作废：令牌出现在参数被改过的请求里就不再可信，执行器会签发新令牌让用户重新确认。
        Object expected = redisTemplate.opsForValue().getAndDelete(PREFIX + token);
        if (expected == null) {
            return ApprovalResult.EXPIRED_OR_USED;
        }
        String actual = fingerprint(userId, toolName, params);
        if (!expected.toString().equals(actual)) {
            return ApprovalResult.PARAMS_MISMATCH;
        }
        return ApprovalResult.OK;
    }

    public boolean verifyAndConsume(String token, String userId, String toolName, Map<String, Object> params) {
        return verifyAndConsumeDetailed(token, userId, toolName, params) == ApprovalResult.OK;
    }

    public boolean cancel(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.delete(PREFIX + token));
    }

    private String fingerprint(String userId, String toolName, Map<String, Object> params) {
        String objectName = String.valueOf(params.getOrDefault("objectName", ""));
        String targetVersionId = String.valueOf(params.getOrDefault("targetVersionId", ""));
        String recycleId = String.valueOf(params.getOrDefault("recycleId", ""));
        String documentId = String.valueOf(params.getOrDefault("documentId", ""));
        String raw = userId + "|" + toolName + "|" + objectName + "|" + targetVersionId + "|" + recycleId
                + "|" + documentId;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("生成审批指纹失败", e);
        }
    }

    public record ApprovalChallenge(String token, long expiresAt) {
    }

    public enum ApprovalResult {
        OK,
        MISSING,
        EXPIRED_OR_USED,
        PARAMS_MISMATCH
    }
}
