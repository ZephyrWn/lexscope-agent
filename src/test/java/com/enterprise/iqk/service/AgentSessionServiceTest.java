package com.enterprise.iqk.service;

import com.enterprise.iqk.mapper.AgentSessionStateMapper;
import com.enterprise.iqk.mapper.ConversationMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AgentSessionServiceTest {
    private static final List<String> SESSION_CONVERSATION_TYPES = List.of(
            "react",
            "chat",
            "pdf",
            "legal",
            "service"
    );

    @Test
    void deleteRemovesSessionStateAndKnownConversationMemory() {
        AgentSessionStateMapper sessionMapper = mock(AgentSessionStateMapper.class);
        ConversationMapper conversationMapper = mock(ConversationMapper.class);
        AgentSessionService service = new AgentSessionService(
                sessionMapper,
                conversationMapper,
                new ObjectMapper()
        );

        service.delete("public", "session-123");

        verify(sessionMapper).deleteByTenantAndSessionId("public", "session-123");
        verifyConversationMemoryDeleted(conversationMapper, "public", "session-123");
        verifyNoMoreInteractions(sessionMapper, conversationMapper);
    }

    @Test
    void deleteIsIdempotentWhenSessionDoesNotExist() {
        AgentSessionStateMapper sessionMapper = mock(AgentSessionStateMapper.class);
        ConversationMapper conversationMapper = mock(ConversationMapper.class);
        AgentSessionService service = new AgentSessionService(
                sessionMapper,
                conversationMapper,
                new ObjectMapper()
        );
        when(sessionMapper.deleteByTenantAndSessionId("public", "missing-session")).thenReturn(0);

        assertThatNoException().isThrownBy(() -> service.delete("public", "missing-session"));

        verify(sessionMapper).deleteByTenantAndSessionId("public", "missing-session");
        verifyConversationMemoryDeleted(conversationMapper, "public", "missing-session");
        verifyNoMoreInteractions(sessionMapper, conversationMapper);
    }

    private static void verifyConversationMemoryDeleted(ConversationMapper conversationMapper,
                                                        String tenantId,
                                                        String sessionId) {
        for (String type : SESSION_CONVERSATION_TYPES) {
            verify(conversationMapper).deleteByTenantAndConversationId(tenantId, type + "::" + sessionId);
        }
    }
}
