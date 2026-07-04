package com.enterprise.iqk.service;

import com.enterprise.iqk.service.LegalInputTriageService.LegalInputTriageType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LegalInputTriageServiceTest {
    private final LegalInputTriageService service = new LegalInputTriageService();

    @Test
    void randomAndGreetingStillCallModelForBoundaryAnswer() {
        assertThat(service.triage("eqweqw", false).type())
                .isEqualTo(LegalInputTriageType.INVALID_INPUT);
        assertThat(service.triage("eqweqw", false).shouldCallModel()).isTrue();
        assertThat(service.triage("....", false).type())
                .isEqualTo(LegalInputTriageType.INVALID_INPUT);
        assertThat(service.triage("你好", false).type())
                .isEqualTo(LegalInputTriageType.OFF_TOPIC);
        assertThat(service.triage("你好", false).shouldCallModel()).isTrue();
    }

    @Test
    void separatesQuickLegalAnswerAndReport() {
        assertThat(service.triage("租房押金", false).type())
                .isEqualTo(LegalInputTriageType.QUICK_LEGAL_QUESTION);
        assertThat(service.triage("什么是违约金", false).type())
                .isEqualTo(LegalInputTriageType.QUICK_LEGAL_QUESTION);
        assertThat(service.triage("告诉我签合同有什么风险", false).type())
                .isEqualTo(LegalInputTriageType.QUICK_LEGAL_QUESTION);
        assertThat(service.triage("日常需要注意哪些法律问题", false).type())
                .isEqualTo(LegalInputTriageType.QUICK_LEGAL_QUESTION);
        assertThat(service.triage("承租人拖欠租金能否解除合同", false).type())
                .isEqualTo(LegalInputTriageType.LEGAL_REPORT);
        assertThat(service.triage("请基于合同生成法律分析报告", false).type())
                .isEqualTo(LegalInputTriageType.LEGAL_REPORT);
    }
}
