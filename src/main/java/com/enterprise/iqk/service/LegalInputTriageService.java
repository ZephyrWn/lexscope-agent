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
            return invalid();
        }
        if (isGreeting(normalized)) {
            return new LegalInputTriageResult(
                    LegalInputTriageType.OFF_TOPIC,
                    "你好，我可以帮你分析合同、租赁、借款、买卖、公司股权等民商事法律问题。请直接描述案情，或上传需要分析的材料。",
                    false,
                    false
            );
        }
        if (isLikelyRandomAscii(normalized)) {
            return invalid();
        }
        if (hasUploadedMaterial && hasDocumentAction(normalized)) {
            return report();
        }
        if (hasExplicitReportIntent(normalized)) {
            return report();
        }
        boolean legal = hasLegalKeyword(normalized);
        if (hasUploadedMaterial && legal) {
            return report();
        }
        if (legal && isConceptQuestion(normalized)) {
            return new LegalInputTriageResult(LegalInputTriageType.QUICK_LEGAL_QUESTION, "", true, false);
        }
        if (legal && isFactRichLegalQuestion(normalized)) {
            return report();
        }
        if (legal) {
            return new LegalInputTriageResult(
                    LegalInputTriageType.NEEDS_CLARIFICATION,
                    clarificationPrompt(normalized),
                    false,
                    false
            );
        }
        return new LegalInputTriageResult(
                LegalInputTriageType.OFF_TOPIC,
                "我主要处理民商事法律问题。请补充具体案情、合同内容、争议点，或上传需要分析的法律材料。",
                false,
                false
        );
    }

    private LegalInputTriageResult invalid() {
        return new LegalInputTriageResult(
                LegalInputTriageType.INVALID_INPUT,
                "没有识别到有效法律问题，请补充案情、合同内容、争议点，或上传需要分析的材料。",
                false,
                false
        );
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
                "生成报告", "分析报告", "研判报告", "实务研判", "法律分析", "结构化分析",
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
                "法", "合同", "租房", "租赁", "押金", "违约", "解除", "赔偿", "欠租", "借款",
                "买卖", "担保", "保证", "股权", "公司", "劳动", "侵权", "证据", "起诉",
                "诉讼", "仲裁", "判决", "裁判", "责任", "权利", "义务", "承租人", "出租人",
                "房东", "租客", "民法典", "合同法", "case", "statute", "contract", "lease",
                "rent", "deposit", "liability", "damages");
    }

    private boolean isConceptQuestion(String value) {
        return containsAny(value,
                "什么是", "是什么意思", "什么意思", "怎么理解", "区别", "定义", "含义",
                "what is", "meaning of", "difference between")
                && value.length() <= 40;
    }

    private boolean isFactRichLegalQuestion(String value) {
        if (!containsAny(value, "能否", "是否", "可以", "怎么", "如何", "为什么", "吗", "？", "?")) {
            return false;
        }
        return value.length() >= 12 && containsAny(value,
                "承租人", "出租人", "房东", "租客", "拖欠", "欠租", "解除", "违约", "赔偿",
                "付款", "交付", "逾期", "拒绝", "扣款", "退还", "合同", "借款", "担保",
                "股权", "公司", "劳动", "起诉");
    }

    private String clarificationPrompt(String value) {
        if (containsAny(value, "押金", "租房", "租赁")) {
            return "这个问题还缺少关键事实。请补充：押金对应的合同约定是什么、对方拒退或扣款的理由是什么、是否有付款凭证和沟通记录。";
        }
        if (containsAny(value, "合同")) {
            return "请补充合同类型、争议条款、履行情况和你想主张的结果；也可以直接上传合同后再让我分析。";
        }
        return "请补充具体案情、双方身份、争议事实和你希望解决的问题；信息补齐后我再做法律分析。";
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
        NEEDS_CLARIFICATION,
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
