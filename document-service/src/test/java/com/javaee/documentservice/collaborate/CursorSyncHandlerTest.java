package com.javaee.documentservice.collaborate;

import com.javaee.common.utils.RedisUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CursorSyncHandlerTest {

    private final Map<Object, Object> cursors = new HashMap<>();
    private CursorSyncHandler handler;

    @BeforeEach
    void setUp() {
        RedisUtils redisUtils = mock(RedisUtils.class);
        doAnswer(invocation -> cursors.put(invocation.getArgument(1), invocation.getArgument(2)))
                .when(redisUtils).hSet(anyString(), anyString(), any());
        when(redisUtils.hGetAll(anyString())).thenReturn(cursors);
        handler = new CursorSyncHandler(redisUtils);
    }

    @Test
    void readsBackAUserNameThatContainsColons() {
        handler.updateCursor(cursor("7", "Ops: night shift", 3, 5, 123L));

        assertThat(handler.getDocumentCursors("doc-1")).singleElement().satisfies(read -> {
            assertThat(read.getUserId()).isEqualTo("7");
            assertThat(read.getUserName()).isEqualTo("Ops: night shift");
            assertThat(read.getFrom()).isEqualTo(3);
            assertThat(read.getTo()).isEqualTo(5);
            assertThat(read.getTimestamp()).isEqualTo(123L);
        });
    }

    @Test
    void skipsAMalformedEntryInsteadOfFailingEveryone() {
        handler.updateCursor(cursor("7", "alice", 1, 2, 9L));
        cursors.put("8", "bob:not-a-number:2:9");

        assertThat(handler.getDocumentCursors("doc-1")).extracting(CursorPosition::getUserId).containsExactly("7");
    }

    private static CursorPosition cursor(String userId, String userName, int from, int to, long timestamp) {
        CursorPosition cursor = new CursorPosition();
        cursor.setDocumentId("doc-1");
        cursor.setUserId(userId);
        cursor.setUserName(userName);
        cursor.setFrom(from);
        cursor.setTo(to);
        cursor.setTimestamp(timestamp);
        return cursor;
    }
}
