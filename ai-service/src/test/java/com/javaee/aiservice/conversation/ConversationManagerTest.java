package com.javaee.aiservice.conversation;

import com.javaee.aiservice.support.JsonRedisFake;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ConversationManagerTest {

    private ConversationManager conversations;

    @BeforeEach
    void setUp() {
        conversations = new ConversationManager(new JsonRedisFake().template());
        ReflectionTestUtils.setField(conversations, "maxMessages", 4);
        ReflectionTestUtils.setField(conversations, "expiryHours", 24);
    }

    @Test
    void keepsTheNewestMessagesInOrder() {
        String id = conversations.createConversation("7");

        conversations.addMessage(id, "q1", "a1");
        conversations.addMessage(id, "q2", "a2");
        conversations.addMessage(id, "q3", "a3");

        assertThat(conversations.getConversationHistory(id))
                .containsExactly("User: q2", "Assistant: a2", "User: q3", "Assistant: a3");
    }

    @Test
    void listsOnlyTheUsersOwnConversationsByLatestActivity() {
        at(1_000);
        String older = conversations.createConversation("7");
        at(2_000);
        String other = conversations.createConversation("8");
        at(3_000);
        String newer = conversations.createConversation("7");
        at(4_000);
        conversations.addMessage(older, "q", "a");

        assertThat(conversations.getUserConversations("7")).containsExactly(older, newer);
        assertThat(conversations.getUserConversations("8")).containsExactly(other);
    }

    @Test
    void aDeletedConversationLeavesTheListAndTheHistory() {
        String id = conversations.createConversation("7");
        conversations.addMessage(id, "q", "a");

        conversations.deleteConversationForUser(id, "7");

        assertThat(conversations.getUserConversations("7")).isEmpty();
        assertThat(conversations.getConversationHistory(id)).isEmpty();
    }

    private void at(long epochMillis) {
        ReflectionTestUtils.setField(conversations, "clock", Clock.fixed(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC));
    }
}
