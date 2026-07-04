package com.enterprise.iqk.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.iqk.domain.Conversation;
import com.enterprise.iqk.mapper.ConversationMapper;
import com.enterprise.iqk.security.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class MysqlChatMemory implements ChatMemory {
    private final ConversationMapper conversationMapper;

    @Override
    public void add(String conversationId, List<Message> messages) {
        String tenantId = currentTenantId();
        for (Message message : messages) {
            Conversation conversation = Conversation.builder()
                    .tenantId(tenantId)
                    .conversationId(conversationId)
                    .createTime(LocalDateTime.now())
                    .message(message.getText())
                    .type(message.getMessageType().getValue())
                    .build();
            conversationMapper.insert(conversation);
        }
    }

    @Override
    public List<Message> get(String conversationId, int lastN) {
        if (lastN <= 0) {
            return List.of();
        }
        List<Conversation> records = conversationMapper.findLatestMessages(currentTenantId(), conversationId, lastN);
        if (records == null || records.isEmpty()) {
            return new ArrayList<>();
        }
        List<Message> messageList = new ArrayList<>();
        for (Conversation record : records) {
            Message message = toMessage(record, conversationId);
            if (message != null) {
                messageList.add(message);
            }
        }
        Collections.reverse(messageList);
        return messageList;
    }

    @Override
    public void clear(String conversationId) {
        conversationMapper.delete(new LambdaQueryWrapper<Conversation>()
                .eq(Conversation::getTenantId, currentTenantId())
                .eq(Conversation::getConversationId, conversationId));
    }

    private Message toMessage(Conversation record, String conversationId) {
        if (MessageType.USER.getValue().equals(record.getType())) {
            return new UserMessage(record.getMessage());
        }
        if (MessageType.ASSISTANT.getValue().equals(record.getType())) {
            return new AssistantMessage(record.getMessage());
        }
        if (MessageType.SYSTEM.getValue().equals(record.getType())) {
            return new SystemMessage(record.getMessage());
        }
        log.warn("skip unsupported chat memory message type: conversationId={}, type={}",
                conversationId, record.getType());
        return null;
    }

    private String currentTenantId() {
        return TenantContext.normalize(MDC.get(TenantContext.TENANT_REQUEST_ATTRIBUTE));
    }
}
