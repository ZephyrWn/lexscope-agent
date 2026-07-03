package com.enterprise.iqk.controller;

import com.enterprise.iqk.domain.vo.LegalAnalysisResponseVO;
import com.enterprise.iqk.repository.ChatHistoryRepository;
import com.enterprise.iqk.security.ApiKeyOrJwtAuthFilter;
import com.enterprise.iqk.security.AuditLogFilter;
import com.enterprise.iqk.security.HttpMetricsFilter;
import com.enterprise.iqk.security.RateLimitFilter;
import com.enterprise.iqk.security.RequestContextFilter;
import com.enterprise.iqk.service.LegalAnalysisService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = LegalAnalysisController.class, excludeFilters = {
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = ApiKeyOrJwtAuthFilter.class),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = RateLimitFilter.class),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = AuditLogFilter.class),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = HttpMetricsFilter.class),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = RequestContextFilter.class)
})
@AutoConfigureMockMvc(addFilters = false)
class LegalAnalysisControllerWebMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private LegalAnalysisService legalAnalysisService;

    @MockBean
    private ChatHistoryRepository chatHistoryRepository;

    @Test
    void analyzeReturnsStructuredLegalJson() throws Exception {
        when(legalAnalysisService.analyze(any(), eq("public"))).thenReturn(LegalAnalysisResponseVO.builder()
                .issue("承租人拖欠租金时能否解除合同")
                .facts(List.of("承租人拖欠租金"))
                .legalRelations(List.of("房屋租赁合同关系"))
                .requestBasis(List.of("解除合同"))
                .disputeFocus(List.of("是否达到解除条件"))
                .legalBasis(List.of("以已上传资料为准"))
                .caseRules(List.of("关注催告和违约程度"))
                .analysis("结合事实—规范—构成要件—结论分析")
                .conclusion("倾向于可以主张解除")
                .evidenceRisks(List.of("补充催告记录"))
                .citations(List.of())
                .disclaimer("本回答仅供初步法律研判参考。")
                .insufficientEvidence(false)
                .build());

        mockMvc.perform(post("/ai/legal/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "chatId": "civil-law-demo",
                                  "question": "承租人拖欠租金能否解除合同？"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.issue").value("承租人拖欠租金时能否解除合同"))
                .andExpect(jsonPath("$.facts[0]").value("承租人拖欠租金"))
                .andExpect(jsonPath("$.legalBasis[0]").value("以已上传资料为准"))
                .andExpect(jsonPath("$.citations").isArray())
                .andExpect(jsonPath("$.insufficientEvidence").value(false));

        verify(chatHistoryRepository).save("legal", "civil-law-demo");
    }

    @Test
    void analyzeRejectsBlankQuestion() throws Exception {
        mockMvc.perform(post("/ai/legal/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "chatId": "civil-law-demo",
                                  "question": ""
                                }
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void analyzeRejectsInvalidLegalQuestionWithoutSavingHistory() throws Exception {
        when(legalAnalysisService.analyze(any(), eq("public")))
                .thenThrow(new IllegalArgumentException("未识别到有效法律问题，请补充事实、材料或具体诉求"));

        mockMvc.perform(post("/ai/legal/analyze")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "chatId": "civil-law-demo",
                                  "question": "eqweqw"
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(chatHistoryRepository, never()).save(eq("legal"), any());
    }
}
