package com.enterprise.iqk.agent.workflow;

import com.enterprise.iqk.agent.harness.AgentObservation;
import com.enterprise.iqk.agent.harness.AgentHarnessService;
import com.enterprise.iqk.domain.IngestionJob;
import com.enterprise.iqk.domain.enums.IngestionJobStatus;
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
import org.springframework.ai.chat.prompt.ChatOptions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkflowReactAgentServiceTest {

    @Test
    void randomInputCallsModelForBoundaryAnswer() {
        TestFixture fixture = fixture("eqweqw", "没有识别到有效法律问题，请补充具体法律问题。");

        ReactChatResponseVO response = fixture.service.chat(fixture.request);

        assertThat(response.getAnswer()).contains("没有识别到有效法律问题");
        assertThat(response.getAnswer()).doesNotContain("实务研判报告");
        assertThat(response.getTrace()).isEmpty();
        verify(fixture.chatClient).prompt();
        verify(fixture.workflowEngine).completeTask("task-triage", WorkflowState.DONE, response.getAnswer());
        verify(fixture.workflowEngine).recordTaskMetrics(eq("REACT"), eq("DONE"), anyLong());
        verify(fixture.tenantCostService).assertBudget(eq("public"), eq("balanced"), anyLong(), eq(600L));
        verify(fixture.tenantCostService).recordUsage(eq("public"), eq("balanced"), anyLong(), anyLong(),
                eq("react_fast"));
        verifyNoInteractions(fixture.agentHarnessService);
    }

    @Test
    void simpleLegalQuestionCallsFastModelWithoutReportTemplate() {
        TestFixture fixture = fixture("告诉我签合同有什么风险",
                "签合同要重点看主体、价款、交付、违约责任和争议解决条款。");

        ReactChatResponseVO response = fixture.service.chat(fixture.request);

        assertThat(response.getAnswer()).contains("签合同");
        assertThat(response.getAnswer()).doesNotContain("实务研判报告");
        assertThat(response.getTrace()).isEmpty();
        verify(fixture.chatClient).prompt();
        verify(fixture.workflowEngine).completeTask("task-triage", WorkflowState.DONE, response.getAnswer());
        verify(fixture.workflowEngine).recordTaskMetrics(eq("REACT"), eq("DONE"), anyLong());
        verify(fixture.tenantCostService).recordUsage(eq("public"), eq("balanced"), anyLong(), anyLong(),
                eq("react_fast"));
        verifyNoInteractions(fixture.agentHarnessService);
    }

    @Test
    void broadDailyLegalQuestionCallsFastModelWithSubstantiveAnswer() {
        TestFixture fixture = fixture("日常需要注意哪些法律问题",
                "日常法律风险通常包括合同签署、消费维权、租房押金、劳动用工、借贷往来、侵权责任和证据保存。");

        ReactChatResponseVO response = fixture.service.chat(fixture.request);

        assertThat(response.getAnswer()).contains("合同").contains("证据");
        assertThat(response.getAnswer()).doesNotContain("请补充具体案情");
        assertThat(response.getAnswer()).doesNotContain("实务研判报告");
        assertThat(response.getTrace()).isEmpty();
        verify(fixture.chatClient).prompt();
        verify(fixture.workflowEngine).completeTask("task-triage", WorkflowState.DONE, response.getAnswer());
        verify(fixture.workflowEngine).recordTaskMetrics(eq("REACT"), eq("DONE"), anyLong());
        verify(fixture.tenantCostService).recordUsage(eq("public"), eq("balanced"), anyLong(), anyLong(),
                eq("react_fast"));
        verifyNoInteractions(fixture.agentHarnessService);
    }

    @Test
    void uploadedReportReturnsOnlyRealCitationsAndAddsMissingMarker() {
        AgentWorkflowEngine workflowEngine = mock(AgentWorkflowEngine.class);
        AgentHarnessService agentHarnessService = mock(AgentHarnessService.class);
        ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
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
        request.setChatId("uploaded-demo");
        request.setPrompt("请总结这份资料的主要法律风险，并列出引用来源");
        request.setModelProfile("balanced");
        AgentTaskRecord task = AgentTaskRecord.builder().taskId("task-report").build();
        AgentStepRecord searchStep = AgentStepRecord.builder().stepId("step-search").build();
        AgentStepRecord finishStep = AgentStepRecord.builder().stepId("step-finish").build();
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
        Map<String, Object> citation = Map.of(
                "index", 1,
                "fileName", "heat-safety-policy.pdf",
                "pageNumber", 1,
                "snippet", "高温作业应评估风险并保留培训记录"
        );
        when(workflowEngine.startTask(eq("public"), eq("REACT"), eq(request.getPrompt()),
                eq("balanced"), eq("uploaded-demo"), isNull())).thenReturn(task);
        when(workflowEngine.startStep(eq("task-report"), anyString(), anyInt(), any()))
                .thenReturn(searchStep, finishStep);
        when(modelRouter.resolve("balanced", "react", "public", "uploaded-demo")).thenReturn(route);
        when(ingestionService.listByChatId("public", "uploaded-demo", 20)).thenReturn(List.of(
                IngestionJob.builder().status(IngestionJobStatus.SUCCEEDED).build()
        ));
        when(agentHarnessService.execute(any())).thenReturn(AgentObservation.success("builtin", Map.of(
                "query", request.getPrompt(),
                "answer", "资料显示存在高温作业风险。",
                "citations", List.of(citation, "source=fallback://planner_unavailable, chunk=1"),
                "evidence", List.of("高温作业应评估风险并保留培训记录", "系统兜底：不应展示")
        ), 1));
        when(tenantCostService.estimateTokens(anyString())).thenReturn(1L);
        when(chatClient.prompt()
                .options(any(ChatOptions.class))
                .system(anyString())
                .user(anyString())
                .call()
                .content()).thenReturn("""
                {"thought":"finish","action":"finish","action_input":{},"answer":"## 1. 问题概括\\n资料涉及高温作业风险。\\n\\n## 2. 案件事实要素\\n资料提示应关注作业风险。\\n\\n## 3. 法律关系与请求基础\\n涉及安全管理义务。\\n\\n## 4. 争议焦点\\n是否充分识别并控制风险。\\n\\n## 5. 规范依据\\n以资料载明要求为准。\\n\\n## 6. 类案规则\\n当前知识库依据不足。\\n\\n## 7. 法律分析\\n应结合资料进行风险控制。\\n\\n## 8. 初步结论\\n倾向于需要完善风险管理。\\n\\n## 9. 证据与风险提示\\n保留培训和检查记录。\\n\\n## 10. 引用来源\\n详见下方参考来源卡片。\\n\\n## 11. 免责声明\\n本回答仅供初步法律研判参考。"}
                """);

        ReactChatResponseVO response = service.chat(request);

        assertThat(response.getCitations()).containsExactly(citation);
        assertThat(response.getEvidence()).containsExactly("高温作业应评估风险并保留培训记录");
        assertThat(response.getAnswer()).contains("参考来源卡片 [1]");
        assertThat(response.getAnswer()).doesNotContain("fallback://");
    }

    private TestFixture fixture(String prompt, String modelAnswer) {
        AgentWorkflowEngine workflowEngine = mock(AgentWorkflowEngine.class);
        AgentHarnessService agentHarnessService = mock(AgentHarnessService.class);
        ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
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
        request.setPrompt(prompt);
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
        when(workflowEngine.startTask(eq("public"), eq("REACT"), eq(prompt),
                eq("balanced"), eq("triage-demo"), isNull())).thenReturn(task);
        when(modelRouter.resolve("balanced", "react", "public", "triage-demo")).thenReturn(route);
        when(ingestionService.listByChatId("public", "triage-demo", 20)).thenReturn(List.of());
        when(tenantCostService.estimateTokens(anyString())).thenReturn(1L);
        when(chatClient.prompt()
                .options(any(ChatOptions.class))
                .system(anyString())
                .user(anyString())
                .call()
                .content()).thenReturn(modelAnswer);
        clearInvocations(chatClient);
        return new TestFixture(service, request, workflowEngine, agentHarnessService, chatClient,
                tenantCostService);
    }

    private record TestFixture(
            WorkflowReactAgentService service,
            ReactChatRequestVO request,
            AgentWorkflowEngine workflowEngine,
            AgentHarnessService agentHarnessService,
            ChatClient chatClient,
            TenantCostService tenantCostService
    ) {
    }
}
