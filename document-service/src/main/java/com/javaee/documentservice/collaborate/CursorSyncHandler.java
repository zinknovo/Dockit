package com.javaee.documentservice.collaborate;

import com.javaee.common.utils.RedisUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
public class CursorSyncHandler {

    private static final Logger log = LoggerFactory.getLogger(CursorSyncHandler.class);

    private static final String REDIS_CURSOR_PREFIX = "collaborate:cursor:";
    private static final long CURSOR_EXPIRE_MINUTES = 5;

    private final RedisUtils redisUtils;

    @Autowired
    public CursorSyncHandler(RedisUtils redisUtils) {
        this.redisUtils = redisUtils;
    }

    public void updateCursor(CursorPosition cursor) {
        String cursorKey = REDIS_CURSOR_PREFIX + cursor.getDocumentId();
        String fieldKey = cursor.getUserId();

        String cursorValue = cursor.getUserName() + ":" + cursor.getFrom() + ":" + cursor.getTo() + ":" + cursor.getTimestamp();
        redisUtils.hSet(cursorKey, fieldKey, cursorValue);
        redisUtils.expire(cursorKey, CURSOR_EXPIRE_MINUTES, TimeUnit.MINUTES);

        log.debug("光标更新: userId={}, documentId={}, pos=[{},{}]",
                cursor.getUserId(), cursor.getDocumentId(), cursor.getFrom(), cursor.getTo());
    }

    public List<CursorPosition> getDocumentCursors(String documentId) {
        String cursorKey = REDIS_CURSOR_PREFIX + documentId;
        Map<Object, Object> cursorMap = redisUtils.hGetAll(cursorKey);
        List<CursorPosition> cursors = new ArrayList<>();

        if (cursorMap != null) {
            for (Map.Entry<Object, Object> entry : cursorMap.entrySet()) {
                CursorPosition cursor = parseCursor(documentId, entry.getKey().toString(), entry.getValue().toString());
                if (cursor != null) {
                    cursors.add(cursor);
                }
            }
        }
        return cursors;
    }

    /**
     * 值是「用户名:from:to:时间戳」。后三段是数字，从右往左切，用户名里带冒号也切得对；
     * 格式不对的条目跳过，不让一条坏数据拖垮整篇文档的光标列表。
     */
    private CursorPosition parseCursor(String documentId, String userId, String value) {
        int timestampAt = value.lastIndexOf(':');
        int toAt = timestampAt > 0 ? value.lastIndexOf(':', timestampAt - 1) : -1;
        int fromAt = toAt > 0 ? value.lastIndexOf(':', toAt - 1) : -1;
        if (fromAt < 0) {
            log.warn("跳过格式不对的光标: documentId={}, userId={}", documentId, userId);
            return null;
        }
        try {
            CursorPosition cursor = new CursorPosition();
            cursor.setDocumentId(documentId);
            cursor.setUserId(userId);
            cursor.setUserName(value.substring(0, fromAt));
            cursor.setFrom(Integer.parseInt(value.substring(fromAt + 1, toAt)));
            cursor.setTo(Integer.parseInt(value.substring(toAt + 1, timestampAt)));
            cursor.setTimestamp(Long.parseLong(value.substring(timestampAt + 1)));
            return cursor;
        } catch (NumberFormatException e) {
            log.warn("跳过格式不对的光标: documentId={}, userId={}", documentId, userId);
            return null;
        }
    }

    public void removeCursor(String documentId, String userId) {
        String cursorKey = REDIS_CURSOR_PREFIX + documentId;
        redisUtils.hDelete(cursorKey, userId);
        log.debug("光标移除: userId={}, documentId={}", userId, documentId);
    }
}