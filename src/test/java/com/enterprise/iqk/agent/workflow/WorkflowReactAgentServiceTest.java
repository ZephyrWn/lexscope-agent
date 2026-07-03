package com.enterprise.iqk.agent.workflow;

import com.enterprise.iqk.agent.harness.AgentHarnessService;
import com.enterprise.iqk.domain.vo.ReactChatRequestVO;
import com.enterprise.iqk.domain.vo.ReactChatResponseVO;
import com.enterprise.iqk.ingestion.IngestionService;
import com.enterprise.iqk.llm.ModelRouter;
import com.enterprise.iqk.service.LegalInputTriageService;
import com.enterprise.iqk.service.TenantCostService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class WorkflowReactAgentServiceTest {

    @Test
    void randomInputReturnsGuidanceWithoutCallingModelOrTools() {
        AgentWorkflowEngine workflowEngine = mock(AgentWorkflowEngine.class);
        AgentHarnessService agentHarnessService = mock(AgentHarnessService.class);
        ChatClient chatClient = mock(ChatClient.class);
        ModelRouter modelRouter = mock(ModelRouter.class);
        TenantCostService tenantCostService = mock(TenantCostService.class);
        IngestionService ingestionService = mock(IngestionService.class);
        WorkflowReactAgentService service = new WorkflowReactAgentService(
                workflowEngine,
                agentHarnessService,
                chatClient,
                modelRouter,
                tenantCostService,
                ingestionService,
                new LegalInputTriageService(),
                new ObjectMapper(),
                new SimpleMeterRegistry()
        );
        ReactChatRequestVO request = new ReactChatRequestVO();
        request.setChatId("triage-demo");
        request.setPrompt("eqweqw");
        request.setModelProfile("balanced");
        AgentTaskRecord task = AgentTaskRecord.builder()
                .taskId("task-triage")
                .build();
        ModelRouter.ModelRouteDecision route = new ModelRouter.ModelRouteDecision(
                "balanced",
                "qwen-plus",
                "balanced",
                false,
                "test",
                "",
                "",
                null
        );
        when(workflowEngine.startTask(eq("public"), eq("REACT"), eq("eqweqw"),
                eq("balanced"), eq("triage-demo"), isNull())).thenReturn(task);
        when(modelRouter.resolve("balanced", "react", "public", "triage-demo")).thenReturn(route);
        when(ingestionService.listByChatId("public", "triage-demo", 20)).thenReturn(List.of());

        ReactChatResponseVO response = service.chat(request);

        assertThat(response.getAnswer()).contains("没有识别到有效法律问题");
        assertThat(response.getAnswer()).doesNotContain("实务研判报告");
        assertThat(response.getTrace()).isEmpty();
        verify(workflowEngine).startTask(eq("public"), eq("REACT"), eq("eqweqw"),
                eq("balanced"), eq("triage-demo"), isNull());
        verify(modelRouter).resolve("balanced", "react", "public", "triage-demo");
        verify(ingestionService).listByChatId("public", "triage-demo", 20);
        verify(workflowEngine).completeTask("task-triage", WorkflowState.DONE, response.getAnswer());
        verify(workflowEngine).recordTaskMetrics(eq("REACT"), eq("DONE"), anyLong());
        verifyNoInteractions(chatClient, agentHarnessService, tenantCostService);
        verifyNoMoreInteractions(workflowEngine, modelRouter, ingestionService);
    }
}
