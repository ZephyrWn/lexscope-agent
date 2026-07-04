package com.enterprise.iqk.service;

import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class LegalInputTriageService {
    private static final Pattern HAN_PATTERN = Pattern.compile("\\p{IsHan}");
    private static final Pattern LETTER_PATTERN = Pattern.compile("[A-Za-z]");
    private static final Pattern PUNCTUATION_ONLY_PATTERN =
            Pattern.compile("^[\\p{Punct}\\p{P}\\s]+$");

    public LegalInputTriageResult triage(String rawPrompt, boolean hasUploadedMaterial) {
        String prompt = normalize(rawPrompt);
        String normalized = prompt.toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(prompt) || PUNCTUATION_ONLY_PATTERN.matcher(prompt).matches()) {
            return boundary(LegalInputTriageType.INVALID_INPUT);
        }
        if (isGreeting(normalized)) {
            return boundary(LegalInputTriageType.OFF_TOPIC);
        }
        if (isLikelyRandomAscii(normalized)) {
            return boundary(LegalInputTriageType.INVALID_INPUT);
        }
        if (hasUploadedMaterial && hasDocumentAction(normalized)) {
            return report();
        }
        if (hasExplicitReportIntent(normalized)) {
            return report();
        }
        boolean legal = hasLegalKeyword(normalized) || hasLegalIntent(normalized);
        if (hasUploadedMaterial && legal) {
            return report();
        }
        if (legal && isFactRichLegalQuestion(normalized)) {
            return report();
        }
        if (legal) {
            return quick(LegalInputTriageType.QUICK_LEGAL_QUESTION);
        }
        return boundary(LegalInputTriageType.OFF_TOPIC);
    }

    private LegalInputTriageResult boundary(LegalInputTriageType type) {
        return new LegalInputTriageResult(type, "", true, false);
    }

    private LegalInputTriageResult quick(LegalInputTriageType type) {
        return new LegalInputTriageResult(type, "", true, false);
    }

    private LegalInputTriageResult report() {
        return new LegalInputTriageResult(LegalInputTriageType.LEGAL_REPORT, "", true, true);
    }

    private boolean isLikelyRandomAscii(String value) {
        if (HAN_PATTERN.matcher(value).find()) {
            return false;
        }
        if (!LETTER_PATTERN.matcher(value).find()) {
            return false;
        }
        return value.length() <= 30 && !hasLegalKeyword(value) && !hasDocumentAction(value);
    }

    private boolean isGreeting(String value) {
        return containsAny(value, "你好", "您好", "hi", "hello", "hey", "在吗", "谢谢", "thanks", "thank you")
                && value.length() <= 12;
    }

    private boolean hasExplicitReportIntent(String value) {
        return containsAny(value,
                "生成报告", "分析报告", "研判报告", "实务研判", "法律分析报告", "结构化分析",
                "争议焦点", "规范依据", "类案规则", "基于材料", "基于合同", "根据材料", "根据合同",
                "分析合同", "审查合同", "合同分析", "整理依据", "提示风险");
    }

    private boolean hasDocumentAction(String value) {
        return containsAny(value,
                "生成", "分析", "总结", "概括", "提取", "整理", "审查", "看看", "这份", "这个",
                "合同", "材料", "文档", "pdf", "附件", "报告", "争议焦点", "风险");
    }

    private boolean hasLegalKeyword(String value) {
        return containsAny(value,
                "法", "合同", "签合同", "租房", "租赁", "押金", "违约", "解除", "赔偿", "欠租",
                "借款", "买卖", "担保", "保证", "股权", "公司", "劳动", "侵权", "证据", "起诉",
                "诉讼", "仲裁", "判决", "裁判", "责任", "权利", "义务", "承租人", "出租人",
                "房东", "租客", "民法典", "合同法", "法律问题", "法律风险", "风险", "风险点",
                "纠纷", "争议", "赔付", "损失", "维权", "合规",
                "case", "statute", "contract", "lease", "rent", "deposit", "liability", "damages");
    }

    private boolean hasLegalIntent(String value) {
        return containsAny(value,
                "能否", "是否", "可以", "怎么", "如何", "为什么", "有什么", "哪些",
                "怎么办", "要注意", "需要注意", "注意哪些", "注意事项", "日常", "平时",
                "会不会", "是不是", "告我", "告诉我");
    }

    private boolean isFactRichLegalQuestion(String value) {
        if (!containsAny(value, "能否", "是否", "可以", "怎么", "如何", "为什么", "吗", "？", "?")) {
            return false;
        }
        int markers = 0;
        for (String marker : new String[] {
                "承租人", "出租人", "房东", "租客", "拖欠", "欠租", "解除", "违约", "赔偿",
                "付款", "交付", "逾期", "拒绝", "扣款", "退还", "借款", "担保",
                "股权", "公司", "劳动", "起诉"
        }) {
            if (value.contains(marker)) {
                markers++;
            }
        }
        return value.length() >= 12 && markers >= 2;
    }

    private String normalize(String value) {
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private boolean containsAny(String text, String... keywords) {
        if (!StringUtils.hasText(text) || keywords == null) {
            return false;
        }
        for (String keyword : keywords) {
            if (StringUtils.hasText(keyword) && text.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public enum LegalInputTriageType {
        INVALID_INPUT,
        OFF_TOPIC,
        QUICK_LEGAL_QUESTION,
        LEGAL_REPORT
    }

    public record LegalInputTriageResult(
            LegalInputTriageType type,
            String reply,
            boolean shouldCallModel,
            boolean shouldUseReportTemplate
    ) {
    }
}
