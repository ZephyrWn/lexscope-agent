package com.enterprise.iqk.service;

import com.enterprise.iqk.constants.LegalAnswerTemplate;
import com.enterprise.iqk.domain.vo.LegalAnalysisRequestVO;
import com.enterprise.iqk.domain.vo.LegalAnalysisResponseVO;
import com.enterprise.iqk.rag.RagAnswerService;
import com.enterprise.iqk.security.TenantContext;
import com.enterprise.iqk.service.LegalInputTriageService.LegalInputTriageResult;
import com.enterprise.iqk.service.LegalInputTriageService.LegalInputTriageType;
import com.enterprise.iqk.util.ConversationIdHelper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class LegalAnalysisService {

    private static final Pattern HEADING_PATTERN =
            Pattern.compile("^\\s*(?:#{1,6}\\s*)?(?:\\d+[.、)]\\s*)?(.+?)\\s*$");
    private static final Pattern LIST_MARKER_PATTERN =
            Pattern.compile("^\\s*(?:[-*+•]\\s+|\\d+[.、)]\\s*)");

    private final RagAnswerService ragAnswerService;
    private final LegalInputTriageService legalInputTriageService;

    public LegalAnalysisResponseVO analyze(LegalAnalysisRequestVO request, String tenantId) {
        String chatId = sanitize(request.getChatId());
        String question = request.getQuestion().trim();
        LegalInputTriageResult triage = legalInputTriageService.triage(question, false);
        if (triage.type() == LegalInputTriageType.INVALID_INPUT
                || triage.type() == LegalInputTriageType.OFF_TOPIC) {
            throw new IllegalArgumentException("未识别到有效法律问题，请补充事实、材料或具体诉求");
        }
        if (triage.type() == LegalInputTriageType.NEEDS_CLARIFICATION
                || triage.type() == LegalInputTriageType.QUICK_LEGAL_QUESTION) {
            return clarificationResponse(question, triage.reply());
        }

        String conversationId = ConversationIdHelper.build("legal", chatId);
        RagAnswerService.RagResult result = ragAnswerService.answer(
                question,
                TenantContext.normalize(tenantId),
                chatId,
                conversationId,
                request.getModelProfile()
        );

        return toResponse(question, result);
    }

    private LegalAnalysisResponseVO clarificationResponse(String question, String reply) {
        String message = StringUtils.hasText(reply)
                ? reply
                : "这个问题不足以生成结构化法律分析报告。请补充具体案情、材料、争议点或诉求。";
        List<String> insufficientList = List.of(message);
        return LegalAnalysisResponseVO.builder()
                .issue(question)
                .facts(insufficientList)
                .legalRelations(insufficientList)
                .requestBasis(insufficientList)
                .disputeFocus(insufficientList)
                .legalBasis(List.of(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE))
                .caseRules(List.of(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE))
                .analysis(message)
                .conclusion("当前信息不足，暂不生成结构化法律分析报告。")
                .evidenceRisks(insufficientList)
                .citations(List.of())
                .disclaimer(LegalAnswerTemplate.DISCLAIMER)
                .insufficientEvidence(true)
                .build();
    }

    private LegalAnalysisResponseVO toResponse(String question, RagAnswerService.RagResult result) {
        String answer = result == null ? "" : emptyIfBlank(result.getAnswer());
        List<RagAnswerService.CitationReference> citations =
                result == null || result.getCitations() == null ? List.of() : result.getCitations();
        boolean insufficient = answer.contains(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE);
        Map<String, String> sections = parseSections(answer);
        if (!LegalAnswerTemplate.containsAllSectionTitles(answer)) {
            return fallbackResponse(question, answer, citations, insufficient || citations.isEmpty());
        }

        List<String> relationAndBasis = toList(sections.get("法律关系与请求基础"), insufficient);
        return LegalAnalysisResponseVO.builder()
                .issue(valueOrFallback(sections.get("问题概括"), question))
                .facts(toList(sections.get("案件事实要素"), insufficient))
                .legalRelations(filterOrAll(relationAndBasis, List.of("关系")))
                .requestBasis(filterOrAll(relationAndBasis, List.of("请求", "抗辩", "基础", "权利", "义务", "解除", "违约")))
                .disputeFocus(toList(sections.get("争议焦点"), insufficient))
                .legalBasis(toList(sections.get("规范依据"), insufficient))
                .caseRules(toList(sections.get("类案规则"), insufficient))
                .analysis(valueOrFallback(sections.get("法律分析"), insufficientNotice(insufficient)))
                .conclusion(valueOrFallback(sections.get("初步结论"), insufficientNotice(insufficient)))
                .evidenceRisks(toList(sections.get("证据与风险提示"), insufficient))
                .citations(citations)
                .disclaimer(valueOrFallback(sections.get("免责声明"), LegalAnswerTemplate.DISCLAIMER))
                .insufficientEvidence(insufficient)
                .build();
    }

    private Map<String, String> parseSections(String answer) {
        Map<String, StringBuilder> builders = new LinkedHashMap<>();
        String currentTitle = null;
        for (String rawLine : emptyIfBlank(answer).split("\\R")) {
            String title = matchingSectionTitle(rawLine);
            if (title != null) {
                currentTitle = title;
                builders.computeIfAbsent(currentTitle, ignored -> new StringBuilder());
                continue;
            }
            if (currentTitle != null) {
                builders.computeIfAbsent(currentTitle, ignored -> new StringBuilder())
                        .append(rawLine)
                        .append('\n');
            }
        }

        Map<String, String> sections = new LinkedHashMap<>();
        for (Map.Entry<String, StringBuilder> entry : builders.entrySet()) {
            sections.put(entry.getKey(), cleanText(entry.getValue().toString()));
        }
        return sections;
    }

    private String matchingSectionTitle(String line) {
        java.util.regex.Matcher matcher = HEADING_PATTERN.matcher(emptyIfBlank(line));
        if (!matcher.matches()) {
            return null;
        }
        String candidate = matcher.group(1).trim();
        return LegalAnswerTemplate.SECTION_TITLES.contains(candidate) ? candidate : null;
    }

    private List<String> toList(String value, boolean insufficient) {
        String cleaned = cleanText(value);
        if (!StringUtils.hasText(cleaned)) {
            return insufficient ? List.of(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE) : List.of();
        }
        List<String> items = new ArrayList<>();
        for (String line : cleaned.split("\\R")) {
            String item = cleanText(LIST_MARKER_PATTERN.matcher(line).replaceFirst(""));
            if (StringUtils.hasText(item)) {
                items.add(item);
            }
        }
        if (items.isEmpty()) {
            items.add(cleaned);
        }
        return items;
    }

    private List<String> filterOrAll(List<String> values, List<String> keywords) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> filtered = values.stream()
                .filter(value -> keywords.stream().anyMatch(value::contains))
                .toList();
        return filtered.isEmpty() ? values : filtered;
    }

    private LegalAnalysisResponseVO fallbackResponse(String question, String answer,
                                                     List<RagAnswerService.CitationReference> citations,
                                                     boolean insufficient) {
        List<String> insufficientList = insufficient
                ? List.of(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE)
                : List.of();
        return LegalAnalysisResponseVO.builder()
                .issue(question)
                .facts(insufficientList)
                .legalRelations(insufficientList)
                .requestBasis(insufficientList)
                .disputeFocus(insufficientList)
                .legalBasis(insufficientList)
                .caseRules(insufficientList)
                .analysis(valueOrFallback(answer, insufficientNotice(insufficient)))
                .conclusion(insufficientNotice(insufficient))
                .evidenceRisks(insufficientList)
                .citations(citations == null ? List.of() : citations)
                .disclaimer(LegalAnswerTemplate.DISCLAIMER)
                .insufficientEvidence(insufficient)
                .build();
    }

    private String insufficientNotice(boolean insufficient) {
        return insufficient ? LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE : "";
    }

    private String valueOrFallback(String value, String fallback) {
        String cleaned = cleanText(value);
        return StringUtils.hasText(cleaned) ? cleaned : emptyIfBlank(fallback);
    }

    private String cleanText(String value) {
        return emptyIfBlank(value)
                .replaceAll("\\r\\n?", "\n")
                .replaceAll("(?m)^\\s+", "")
                .replaceAll("[ \\t]+", " ")
                .trim();
    }

    private String sanitize(String value) {
        return emptyIfBlank(value).replace("'", "").trim();
    }

    private String emptyIfBlank(String value) {
        return StringUtils.hasText(value) ? value : "";
    }
}
