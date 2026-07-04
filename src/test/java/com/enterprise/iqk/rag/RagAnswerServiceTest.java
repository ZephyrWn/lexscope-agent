package com.enterprise.iqk.rag;

import com.enterprise.iqk.config.properties.RagProperties;
import com.enterprise.iqk.llm.ModelRouter;
import com.enterprise.iqk.service.TenantCostService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagAnswerServiceTest {

    @Test
    void fallsBackToSameChatDocumentsWhenStrictSimilaritySearchIsEmpty() {
        VectorStore vectorStore = mock(VectorStore.class);
        ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        ModelRouter modelRouter = mock(ModelRouter.class);
        TenantCostService tenantCostService = mock(TenantCostService.class);
        RagProperties ragProperties = new RagProperties();
        ragProperties.setRetrieveTopK(3);
        ragProperties.setRerankTopK(2);
        ragProperties.setSimilarityThreshold(0.88);
        RagAnswerService service = new RagAnswerService(
                vectorStore,
                chatClient,
                modelRouter,
                ragProperties,
                new SimpleMeterRegistry(),
                tenantCostService
        );
        Document document = new Document(
                "高温作业制度要求识别热射病风险，保留培训、排班、降温和应急处置记录。",
                Map.of(
                        "tenant_id", "public",
                        "chat_id", "demo-chat",
                        "job_id", "job-1",
                        "file_name", "heat-safety-policy.pdf",
                        "page_number", 1,
                        "chunk_index", 0
                )
        );
        ModelRouter.ModelRouteDecision route = new ModelRouter.ModelRouteDecision(
                "balanced", "qwen-plus", "balanced", false, "test", "", "", null
        );

        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(), List.of(document));
        when(modelRouter.resolve("balanced", "rag", "public", "demo-chat")).thenReturn(route);
        when(tenantCostService.estimateTokens(anyString())).thenReturn(1L);
        when(chatClient.prompt()
                .options(any(ChatOptions.class))
                .system(anyString())
                .user(anyString())
                .advisors(anyAdvisorConsumer())
                .call()
                .content()).thenReturn("资料显示主要风险包括高温作业识别、培训留痕和应急处置不足。");

        RagAnswerService.RagResult result = service.answer(
                "请总结这份资料的主要法律风险，并列出引用来源",
                "public",
                "demo-chat",
                "react::demo-chat",
                "balanced"
        );

        assertThat(result.getCitations()).hasSize(1);
        assertThat(result.getCitations().get(0).getFileName()).isEqualTo("heat-safety-policy.pdf");
        assertThat(result.getCitations().get(0).getPageNumber()).isEqualTo(1);
        assertThat(result.getEvidence()).hasSize(1);
        assertThat(result.getAnswer()).contains("[1]");
        assertThat(result.getAnswer()).doesNotContain("fallback://");

        ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore, times(2)).similaritySearch(requestCaptor.capture());
        assertThat(requestCaptor.getAllValues().get(0).getSimilarityThreshold()).isEqualTo(0.88);
        assertThat(requestCaptor.getAllValues().get(1).getSimilarityThreshold()).isZero();
    }

    private Consumer<ChatClient.AdvisorSpec> anyAdvisorConsumer() {
        return any();
    }
}
