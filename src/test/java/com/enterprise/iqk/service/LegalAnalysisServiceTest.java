package com.enterprise.iqk.service;

import com.enterprise.iqk.constants.LegalAnswerTemplate;
import com.enterprise.iqk.domain.vo.LegalAnalysisRequestVO;
import com.enterprise.iqk.domain.vo.LegalAnalysisResponseVO;
import com.enterprise.iqk.rag.RagAnswerService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class LegalAnalysisServiceTest {

    @Test
    void insufficientEvidenceStillReturnsCompleteStructure() {
        RagAnswerService ragAnswerService = mock(RagAnswerService.class);
        LegalAnalysisService service = new LegalAnalysisService(
                ragAnswerService,
                new LegalInputTriageService()
        );
        LegalAnalysisRequestVO request = request("civil-law-demo",
                "房屋租赁合同中，承租人长期拖欠租金，出租人能否解除合同？");
        when(ragAnswerService.answer(
                request.getQuestion(),
                "public",
                "civil-law-demo",
                "legal::civil-law-demo",
                null
        )).thenReturn(RagAnswerService.RagResult.builder()
                .answer(LegalAnswerTemplate.insufficientEvidenceAnswer(request.getQuestion()))
                .citations(List.of())
                .evidence(List.of())
                .build());

        LegalAnalysisResponseVO response = service.analyze(request, "public");

        assertThat(response.getIssue()).contains("承租人长期拖欠租金");
        assertThat(response.getFacts()).anyMatch(item ->
                item.contains(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE));
        assertThat(response.getLegalBasis()).anyMatch(item ->
                item.contains(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE));
        assertThat(response.getCaseRules()).anyMatch(item ->
                item.contains(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE));
        assertThat(response.getAnalysis()).contains(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE);
        assertThat(response.getCitations()).isEmpty();
        assertThat(response.getDisclaimer()).isEqualTo(LegalAnswerTemplate.DISCLAIMER);
        assertThat(response.isInsufficientEvidence()).isTrue();
        verify(ragAnswerService).answer(
                request.getQuestion(),
                "public",
                "civil-law-demo",
                "legal::civil-law-demo",
                null
        );
        verifyNoMoreInteractions(ragAnswerService);
    }

    @Test
    void parsesFixedLegalReportSectionsIntoJsonFields() {
        RagAnswerService ragAnswerService = mock(RagAnswerService.class);
        LegalAnalysisService service = new LegalAnalysisService(
                ragAnswerService,
                new LegalInputTriageService()
        );
        LegalAnalysisRequestVO request = request("rent-case", "承租人拖欠租金能否解除合同？");
        RagAnswerService.CitationReference citation = RagAnswerService.CitationReference.builder()
                .index(1)
                .fileName("租赁合同.pdf")
                .pageNumber(3)
                .snippet("承租人逾期支付租金")
                .debug(Map.of("chat_id", "rent-case"))
                .build();
        when(ragAnswerService.answer(request.getQuestion(), "tenant-a", "rent-case",
                "legal::rent-case", null)).thenReturn(RagAnswerService.RagResult.builder()
                .answer("""
                        ## 1. 问题概括
                        判断出租人能否解除房屋租赁合同。

                        ## 2. 案件事实要素
                        - 承租人长期拖欠租金。

                        ## 3. 法律关系与请求基础
                        - 双方存在房屋租赁合同关系。
                        - 出租人的请求基础可能是解除合同并请求支付欠租。

                        ## 4. 争议焦点
                        - 拖欠租金是否达到解除条件。

                        ## 5. 规范依据
                        - 以已上传合同和可确认规范为准。

                        ## 6. 类案规则
                        - 类案通常关注催告、欠租金额和违约程度。

                        ## 7. 法律分析
                        需要结合事实—规范—构成要件—结论判断解除条件。

                        ## 8. 初步结论
                        倾向于可以主张解除，但仍需结合合同约定。

                        ## 9. 证据与风险提示
                        - 需要保留催告和欠租凭证。

                        ## 10. 引用来源
                        详见下方参考来源卡片。

                        ## 11. 免责声明
                        本回答仅供初步法律研判参考，不替代执业律师结合完整材料出具的正式法律意见。
                        """)
                .citations(List.of(citation))
                .evidence(List.of("承租人逾期支付租金"))
                .build());

        LegalAnalysisResponseVO response = service.analyze(request, "tenant-a");

        assertThat(response.getIssue()).contains("出租人能否解除");
        assertThat(response.getFacts()).containsExactly("承租人长期拖欠租金。");
        assertThat(response.getLegalRelations()).containsExactly("双方存在房屋租赁合同关系。");
        assertThat(response.getRequestBasis()).containsExactly("出租人的请求基础可能是解除合同并请求支付欠租。");
        assertThat(response.getDisputeFocus()).containsExactly("拖欠租金是否达到解除条件。");
        assertThat(response.getLegalBasis()).containsExactly("以已上传合同和可确认规范为准。");
        assertThat(response.getCaseRules()).containsExactly("类案通常关注催告、欠租金额和违约程度。");
        assertThat(response.getConclusion()).contains("倾向于可以主张解除");
        assertThat(response.getEvidenceRisks()).containsExactly("需要保留催告和欠租凭证。");
        assertThat(response.getCitations()).containsExactly(citation);
        assertThat(response.isInsufficientEvidence()).isFalse();
    }

    @Test
    void invalidInputDoesNotCallRagOrGenerateReport() {
        RagAnswerService ragAnswerService = mock(RagAnswerService.class);
        LegalAnalysisService service = new LegalAnalysisService(
                ragAnswerService,
                new LegalInputTriageService()
        );

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.analyze(request("random", "eqweqw"), "public"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("未识别到有效法律问题");

        verifyNoMoreInteractions(ragAnswerService);
    }

    @Test
    void insufficientLegalIntentAsksForMoreFactsWithoutRagReport() {
        RagAnswerService ragAnswerService = mock(RagAnswerService.class);
        LegalAnalysisService service = new LegalAnalysisService(
                ragAnswerService,
                new LegalInputTriageService()
        );

        LegalAnalysisResponseVO response = service.analyze(request("deposit", "租房押金"), "public");

        assertThat(response.getAnalysis()).contains("押金");
        assertThat(response.getConclusion()).contains("暂不生成结构化法律分析报告");
        assertThat(response.getCitations()).isEmpty();
        assertThat(response.isInsufficientEvidence()).isTrue();
        verifyNoMoreInteractions(ragAnswerService);
    }

    private LegalAnalysisRequestVO request(String chatId, String question) {
        LegalAnalysisRequestVO request = new LegalAnalysisRequestVO();
        request.setChatId(chatId);
        request.setQuestion(question);
        return request;
    }
}
