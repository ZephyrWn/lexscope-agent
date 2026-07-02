package com.enterprise.iqk.controller;

import com.enterprise.iqk.agent.workflow.WorkflowReactAgentService;
import com.enterprise.iqk.domain.vo.ReactChatRequestVO;
import com.enterprise.iqk.domain.vo.ReactChatResponseVO;
import com.enterprise.iqk.repository.ChatHistoryRepository;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class ReactControllerTest {

    @Test
    void chatDelegatesToWorkflowServiceAndKeepsHistorySave() {
        WorkflowReactAgentService workflowReactAgentService = mock(WorkflowReactAgentService.class);
        ChatHistoryRepository chatHistoryRepository = mock(ChatHistoryRepository.class);
        ReactController controller = new ReactController(workflowReactAgentService, chatHistoryRepository);

        ReactChatRequestVO request = new ReactChatRequestVO();
        request.setChatId("civil-law-demo");
        request.setPrompt("房屋租赁合同解除条件是什么？");
        ReactChatResponseVO response = ReactChatResponseVO.builder()
                .ok(1)
                .chatId("civil-law-demo")
                .answer("初步分析结果")
                .build();
        when(workflowReactAgentService.chat(request)).thenReturn(response);

        ReactChatResponseVO actual = controller.chat(request);

        assertThat(actual).isSameAs(response);
        verify(workflowReactAgentService).chat(request);
        verify(chatHistoryRepository).save("react", "civil-law-demo");
        verifyNoMoreInteractions(workflowReactAgentService, chatHistoryRepository);
    }

    @Test
    void streamDelegatesToWorkflowServiceAndKeepsHistorySave() {
        WorkflowReactAgentService workflowReactAgentService = mock(WorkflowReactAgentService.class);
        ChatHistoryRepository chatHistoryRepository = mock(ChatHistoryRepository.class);
        ReactController controller = new ReactController(workflowReactAgentService, chatHistoryRepository);

        ReactChatRequestVO request = new ReactChatRequestVO();
        request.setChatId("civil-law-demo");
        request.setPrompt("这个案件的核心争议焦点是什么？");
        Flux<String> stream = Flux.just("event: done\n\n");
        when(workflowReactAgentService.stream(request)).thenReturn(stream);

        Flux<String> actual = controller.chatStream(request);

        assertThat(actual).isSameAs(stream);
        verify(chatHistoryRepository).save("react", "civil-law-demo");
        verify(workflowReactAgentService).stream(request);
        verifyNoMoreInteractions(workflowReactAgentService, chatHistoryRepository);
    }
}
