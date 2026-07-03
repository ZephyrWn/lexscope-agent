package com.enterprise.iqk.constants;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LegalAnswerTemplateTest {

    @Test
    void finalInstructionContainsFixedLegalReportSectionsAndRules() {
        String instruction = LegalAnswerTemplate.finalAnswerInstruction();
        String[] sectionTitles = LegalAnswerTemplate.SECTION_TITLES.toArray(String[]::new);

        assertThat(LegalAnswerTemplate.SECTION_TITLES).containsExactly(
                "问题概括",
                "案件事实要素",
                "法律关系与请求基础",
                "争议焦点",
                "规范依据",
                "类案规则",
                "法律分析",
                "初步结论",
                "证据与风险提示",
                "引用来源",
                "免责声明"
        );
        assertThat(instruction).contains(sectionTitles);
        assertThat(instruction)
                .contains("当前知识库依据不足")
                .contains("事实—规范—构成要件—结论")
                .contains("不得编造法条、案例编号、法院名称、裁判观点或引用来源")
                .contains("不替代执业律师正式法律意见");
    }

    @Test
    void insufficientEvidenceAnswerStillUsesFixedStructure() {
        String answer = LegalAnswerTemplate.insufficientEvidenceAnswer("承租人长期拖欠租金，出租人能否解除合同？");
        String[] sectionTitles = LegalAnswerTemplate.SECTION_TITLES.toArray(String[]::new);

        assertThat(answer).contains(sectionTitles);
        assertThat(answer)
                .contains("承租人长期拖欠租金")
                .contains("当前知识库依据不足")
                .contains(LegalAnswerTemplate.DISCLAIMER);
        assertThat(LegalAnswerTemplate.containsAllSectionTitles(answer)).isTrue();
    }

    @Test
    void ragSystemPromptsReuseTheSameLegalTemplate() {
        String[] sectionTitles = LegalAnswerTemplate.SECTION_TITLES.toArray(String[]::new);

        assertThat(SystemConstants.RAG_ANSWER_SYSTEM)
                .contains("实务研判报告")
                .contains(sectionTitles)
                .contains("当前知识库依据不足");
        assertThat(SystemConstants.HYBRID_RAG_ANSWER_SYSTEM)
                .contains("实务研判报告")
                .contains(sectionTitles)
                .contains("当前知识库依据不足");
    }
}
