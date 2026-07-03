package com.enterprise.iqk.service;

import com.enterprise.iqk.agent.harness.AgentAction;
import com.enterprise.iqk.agent.harness.AgentHarnessService;
import com.enterprise.iqk.constants.LegalAnswerTemplate;
import com.enterprise.iqk.domain.vo.ReactChatRequestVO;
import com.enterprise.iqk.domain.vo.ReactChatResponseVO;
import com.enterprise.iqk.domain.vo.ReactTraceStepVO;
import com.enterprise.iqk.llm.ModelRouter;
import com.enterprise.iqk.security.TenantContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Service
@RequiredArgsConstructor
public class ReactAgentService {
    private static final int MAX_STEPS = 4;
    private static final String FAST_ANSWER_SYSTEM =
            "你是法律智能问答助手，请用中文给出结构化、审慎、可追溯的初步法律研判。";
    private static final String FINAL_ANSWER_SYSTEM =
            "你是 LexScope Agent，请结合研判轨迹和观察信息给出专业、审慎、可追溯的民商法实务研判报告。";

    private final AgentHarnessService agentHarnessService;
    private final ChatClient chatClient;
    private final ModelRouter modelRouter;
    private final TenantCostService tenantCostService;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public ReactChatResponseVO chat(ReactChatRequestVO request) {
        validateRequest(request);
        String tenantId = currentTenantId();
        ModelRouter.ModelRouteDecision routeDecision = resolveRouteDecision(
                request.getModelProfile(),
                "react",
                request.getChatId(),
                tenantId
        );

        if (shouldUseFastAnswer(request)) {
            String answer = fastAnswer(request, routeDecision, tenantId);
            return success(request.getChatId(), answer, List.of(), routeDecision);
        }

        List<ReactTraceStepVO> trace = new ArrayList<>();
        String rollingContext = "";

        for (int step = 1; step <= MAX_STEPS; step++) {
            ReasonDecision decision = reason(request, rollingContext, trace, routeDecision, tenantId);

            if ("finish".equals(decision.action())) {
                String answer = hasStructuredAnswer(decision)
                        ? decision.answer()
                        : summarizeAnswer(request, trace, rollingContext, routeDecision, tenantId);
                Map<String, Object> observation = new LinkedHashMap<>();
                observation.put("status", "completed");
                if (decision.citations() != null && !decision.citations().isEmpty()) {
                    observation.put("citations", decision.citations());
                }
                if (decision.evidence() != null && !decision.evidence().isEmpty()) {
                    observation.put("evidence", decision.evidence());
                }
                trace.add(ReactTraceStepVO.builder()
                        .step(step)
                        .thought(decision.thought())
                        .action("finish")
                        .actionInput(decision.actionInput())
                        .observation(observation)
                        .build());
                return success(request.getChatId(), answer, trace, routeDecision);
            }

            Object observation = executeAction(request, decision.action(), decision.actionInput(), tenantId);
            trace.add(ReactTraceStepVO.builder()
                    .step(step)
                    .thought(decision.thought())
                    .action(decision.action())
                    .actionInput(decision.actionInput())
                    .observation(observation)
                    .build());

            rollingContext = appendContext(rollingContext, decision.action(), observation);
        }

        String answer = summarizeAnswer(request, trace, rollingContext, routeDecision, tenantId);
        return success(request.getChatId(), answer, trace, routeDecision);
    }

    public Flux<String> stream(ReactChatRequestVO request) {
        long startedNs = System.nanoTime();
        AtomicReference<Long> firstTokenLatencyMsRef = new AtomicReference<>(null);
        AtomicReference<String> outcomeRef = new AtomicReference<>("error");

        return Flux.defer(() -> {
                    validateRequest(request);
                    String tenantId = currentTenantId();
                    ModelRouter.ModelRouteDecision routeDecision = resolveRouteDecision(
                            request.getModelProfile(),
                            "react",
                            request.getChatId(),
                            tenantId
                    );

                    if (shouldUseFastAnswer(request)) {
                        return streamFastAnswer(request, routeDecision, tenantId, startedNs, firstTokenLatencyMsRef, outcomeRef);
                    }

                    List<ReactTraceStepVO> trace = new ArrayList<>();
                    String rollingContext = "";
                    String directAnswer = "";

                    for (int step = 1; step <= MAX_STEPS; step++) {
                        ReasonDecision decision = reason(request, rollingContext, trace, routeDecision, tenantId);
                        if ("finish".equals(decision.action())) {
                            Map<String, Object> observation = new LinkedHashMap<>();
                            observation.put("status", "completed");
                            if (decision.citations() != null && !decision.citations().isEmpty()) {
                                observation.put("citations", decision.citations());
                            }
                            if (decision.evidence() != null && !decision.evidence().isEmpty()) {
                                observation.put("evidence", decision.evidence());
                            }
                            trace.add(ReactTraceStepVO.builder()
                                    .step(step)
                                    .thought(decision.thought())
                                    .action("finish")
                                    .actionInput(decision.actionInput())
                                    .observation(observation)
                                    .build());
                            directAnswer = hasStructuredAnswer(decision) ? emptyIfBlank(decision.answer()) : "";
                            break;
                        }

                        Object observation = executeAction(request, decision.action(), decision.actionInput(), tenantId);
                        trace.add(ReactTraceStepVO.builder()
                                .step(step)
                                .thought(decision.thought())
                                .action(decision.action())
                                .actionInput(decision.actionInput())
                                .observation(observation)
                                .build());
                        rollingContext = appendContext(rollingContext, decision.action(), observation);
                    }

                    Flux<String> traceFlux = Flux.fromIterable(trace)
                            .map(step -> formatSse("trace", toJson(step)));
                    StringBuilder answerBuilder = new StringBuilder();

                    Flux<String> answerSourceFlux = StringUtils.hasText(directAnswer)
                            ? streamAnswerChunks(directAnswer)
                            : callModelStream(
                            FINAL_ANSWER_SYSTEM,
                            buildFinalPrompt(request, trace, rollingContext),
                            routeDecision,
                            tenantId,
                            "react_final"
                    );

                    Flux<String> tokenFlux = answerSourceFlux
                            .map(token -> {
                                if (firstTokenLatencyMsRef.get() == null) {
                                    firstTokenLatencyMsRef.set(elapsedMs(startedNs));
                                }
                                answerBuilder.append(token);
                                return formatSse("token", toJson(Map.of("token", token)));
                            });

                    return Flux.concat(traceFlux, tokenFlux)
                            .concatWith(Flux.defer(() -> {
                                if (firstTokenLatencyMsRef.get() == null) {
                                    firstTokenLatencyMsRef.set(elapsedMs(startedNs));
                                }
                                ReactChatResponseVO response = success(request.getChatId(), answerBuilder.toString(), trace, routeDecision);
                                outcomeRef.set("success");
                                return Flux.just(formatSse("done", toJson(response)));
                            }));
                })
                .onErrorResume(ex -> {
                    String message = StringUtils.hasText(ex.getMessage()) ? ex.getMessage() : "stream failed";
                    return Flux.just(formatSse("error", toJson(Map.of("message", message))));
                })
                .doFinally(signal -> recordStreamMetrics(startedNs, firstTokenLatencyMsRef.get(), outcomeRef.get()));
    }

    private long elapsedMs(long startedNs) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs);
    }

    private void recordStreamMetrics(long startedNs, Long firstTokenLatencyMs, String outcome) {
        long totalLatencyMs = elapsedMs(startedNs);
        Timer.builder("react.stream.total.latency")
                .description("End-to-end latency for /ai/react/chat/stream")
                .tag("outcome", outcome)
                .publishPercentileHistogram()
                .register(meterRegistry)
                .record(totalLatencyMs, TimeUnit.MILLISECONDS);

        if (firstTokenLatencyMs != null) {
            Timer.builder("react.stream.first_token.latency")
                    .description("Time-to-first-token latency for /ai/react/chat/stream")
                    .tag("outcome", outcome)
                    .publishPercentileHistogram()
                    .register(meterRegistry)
                    .record(firstTokenLatencyMs, TimeUnit.MILLISECONDS);
        }

        Counter.builder("react.stream.requests")
                .description("Total streamed ReAct requests")
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
    }

    private ReasonDecision reason(ReactChatRequestVO request,
                                  String rollingContext,
                                  List<ReactTraceStepVO> trace,
                                  ModelRouter.ModelRouteDecision routeDecision,
                                  String tenantId) {
        String planningPrompt = """
                You are a ReAct planner for LexScope Agent, a civil and commercial law case analysis and regulation retrieval assistant.
                Prefer rag_search when the user asks about cases, statutes, contracts, legal rules, citations, PDF documents, or knowledge base evidence.
                You must choose exactly one action for the next step.
                If you choose finish for a legal answer, the answer field must follow the fixed Chinese legal report structure below; otherwise leave answer empty and let the final writer draft it.
                %n
                Fixed legal report requirements:
                %s
                %n
                Allowed actions:
                - query_school
                - query_course
                - add_course_reservation
                - rag_search
                - finish
                %n
                Return JSON only:
                {
                  "thought": "short reasoning",
                  "action": "one action from list",
                  "action_input": {"key":"value"},
                  "answer": "only provide when action is finish"
                }
                %n
                User question:
                %s
                %n
                Rolling context:
                %s
                %n
                Existing trace:
                %s%n""".formatted(
                LegalAnswerTemplate.finalAnswerInstruction(),
                request.getPrompt(),
                emptyIfBlank(rollingContext),
                toJson(trace)
        );

        try {
            String raw = callModel(
                    "You are strict JSON ReAct planner. Return valid JSON only.",
                    planningPrompt,
                    routeDecision,
                    tenantId,
                    "react_planner"
            );
            return parseDecision(raw);
        } catch (RuntimeException ex) {
            return fallbackDecision(request.getPrompt());
        }
    }

    private Map<String, Object> executeAction(ReactChatRequestVO request,
                                              String action,
                                              Map<String, Object> actionInput,
                                              String tenantId) {
        return agentHarnessService.execute(new AgentAction(
                action,
                actionInput,
                request.getPrompt(),
                tenantId,
                request.getChatId(),
                request.getModelProfile(),
                "",
                ""
        )).toMap();
    }

    private boolean shouldUseFastAnswer(ReactChatRequestVO request) {
        String prompt = emptyIfBlank(request == null ? "" : request.getPrompt());
        String normalized = prompt.toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(normalized) || normalized.length() > 100) {
            return false;
        }

        if (containsAny(normalized,
                "上传", "材料", "文档", "pdf", "附件", "检索", "引用", "来源", "出处",
                "法条", "法规", "案例", "判决", "裁判", "类案", "争议焦点", "研判报告",
                "生成报告", "报告", "根据以下", "如下", "证据", "依据", "合同条款")) {
            return false;
        }

        return containsAny(normalized,
                "是什么", "什么意思", "怎么理解", "区别", "能否", "是否", "可以", "如何",
                "怎么", "为什么", "有哪些", "责任", "风险", "期限", "违约", "解除",
                "赔偿", "合同", "租赁", "公司", "股权", "担保", "借款", "买卖");
    }

    private String fastAnswer(ReactChatRequestVO request,
                              ModelRouter.ModelRouteDecision routeDecision,
                              String tenantId) {
        String answer = callModel(
                FAST_ANSWER_SYSTEM,
                buildFastAnswerPrompt(request),
                routeDecision,
                tenantId,
                "react_fast"
        );
        return StringUtils.hasText(answer) ? answer : "当前未能生成答案，请稍后重试。";
    }

    private Flux<String> streamFastAnswer(ReactChatRequestVO request,
                                          ModelRouter.ModelRouteDecision routeDecision,
                                          String tenantId,
                                          long startedNs,
                                          AtomicReference<Long> firstTokenLatencyMsRef,
                                          AtomicReference<String> outcomeRef) {
        StringBuilder answerBuilder = new StringBuilder();
        return callModelStream(
                FAST_ANSWER_SYSTEM,
                buildFastAnswerPrompt(request),
                routeDecision,
                tenantId,
                "react_fast"
        )
                .map(token -> {
                    if (firstTokenLatencyMsRef.get() == null) {
                        firstTokenLatencyMsRef.set(elapsedMs(startedNs));
                    }
                    answerBuilder.append(token);
                    return formatSse("token", toJson(Map.of("token", token)));
                })
                .concatWith(Flux.defer(() -> {
                    if (firstTokenLatencyMsRef.get() == null) {
                        firstTokenLatencyMsRef.set(elapsedMs(startedNs));
                    }
                    ReactChatResponseVO response = success(request.getChatId(), answerBuilder.toString(), List.of(), routeDecision);
                    outcomeRef.set("success");
                    return Flux.just(formatSse("done", toJson(response)));
                }));
    }

    private String buildFastAnswerPrompt(ReactChatRequestVO request) {
        return """
                用户问题:
                %s

                请用 3-5 句中文简明回答这个普通法律概念或规则问题。
                不要输出“实务研判报告”，不要使用 11 段报告标题。
                如果缺少具体案情，请只说明一般理解，并提示用户补充事实后再做具体判断。
                不得编造法条、案例编号、法院名称、裁判观点或引用来源。
                """.formatted(emptyIfBlank(request.getPrompt()));
    }

    private String summarizeAnswer(ReactChatRequestVO request,
                                   List<ReactTraceStepVO> trace,
                                   String rollingContext,
                                   ModelRouter.ModelRouteDecision routeDecision,
                                   String tenantId) {
        String finalPrompt = buildFinalPrompt(request, trace, rollingContext);
        try {
            String answer = callModel(
                    FINAL_ANSWER_SYSTEM,
                    finalPrompt,
                    routeDecision,
                    tenantId,
                    "react_final"
            );
            if (StringUtils.hasText(answer)) {
                return answer;
            }
        } catch (RuntimeException ignored) {
            // fallback below
        }
        return "当前未能生成最终答案，请稍后重试。";
    }

    private String buildFinalPrompt(ReactChatRequestVO request,
                                    List<ReactTraceStepVO> trace,
                                    String rollingContext) {
        return """
                用户问题:
                %s
                %n
                研判轨迹:
                %s
                %n
                观察上下文:
                %s
                %n
                请输出最终中文答案，默认按固定“实务研判报告”结构组织。即使依据不足，也保留对应标题并明确说明“当前知识库依据不足”。

                %s
                %n""".formatted(request.getPrompt(), toJson(trace), emptyIfBlank(rollingContext), LegalAnswerTemplate.finalAnswerInstruction());
    }

    private ModelRouter.ModelRouteDecision resolveRouteDecision(String requestedProfile,
                                                                String endpoint,
                                                                String subjectKey,
                                                                String tenantId) {
        return modelRouter.resolve(requestedProfile, endpoint, tenantId, subjectKey);
    }

    private ChatClient.ChatClientRequestSpec routedPrompt(ModelRouter.ModelRouteDecision decision) {
        return chatClient.prompt()
                .options(ChatOptions.builder().model(decision.model()).build());
    }

    private String callModel(String systemPrompt,
                             String userPrompt,
                             ModelRouter.ModelRouteDecision routeDecision,
                             String tenantId,
                             String endpointTag) {
        long inputTokens = tenantCostService.estimateTokens(systemPrompt) + tenantCostService.estimateTokens(userPrompt);
        tenantCostService.assertBudget(tenantId, routeDecision.costTier(), inputTokens, 600);
        String output = routedPrompt(routeDecision)
                .system(systemPrompt)
                .user(userPrompt)
                .call()
                .content();
        long outputTokens = tenantCostService.estimateTokens(output);
        tenantCostService.recordUsage(tenantId, routeDecision.costTier(), inputTokens, outputTokens, endpointTag);
        return output;
    }

    private Flux<String> callModelStream(String systemPrompt,
                                         String userPrompt,
                                         ModelRouter.ModelRouteDecision routeDecision,
                                         String tenantId,
                                         String endpointTag) {
        long inputTokens = tenantCostService.estimateTokens(systemPrompt) + tenantCostService.estimateTokens(userPrompt);
        tenantCostService.assertBudget(tenantId, routeDecision.costTier(), inputTokens, 600);

        StringBuilder outputCollector = new StringBuilder();
        AtomicBoolean usageRecorded = new AtomicBoolean(false);
        return routedPrompt(routeDecision)
                .system(systemPrompt)
                .user(userPrompt)
                .stream()
                .content()
                .doOnNext(chunk -> outputCollector.append(emptyIfBlank(chunk)))
                .doFinally(signalType -> {
                    if (!usageRecorded.compareAndSet(false, true)) {
                        return;
                    }
                    long outputTokens = tenantCostService.estimateTokens(outputCollector.toString());
                    tenantCostService.recordUsage(tenantId, routeDecision.costTier(), inputTokens, outputTokens, endpointTag);
                });
    }

    private Flux<String> streamAnswerChunks(String answer) {
        String text = emptyIfBlank(answer);
        if (!StringUtils.hasText(text)) {
            return Flux.empty();
        }

        List<String> chunks = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        int codePointCount = 0;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            chunk.appendCodePoint(codePoint);
            offset += Character.charCount(codePoint);
            codePointCount++;

            if (codePointCount >= 3 || isNaturalStreamBreak(codePoint)) {
                chunks.add(chunk.toString());
                chunk.setLength(0);
                codePointCount = 0;
            }
        }
        if (chunk.length() > 0) {
            chunks.add(chunk.toString());
        }
        return Flux.fromIterable(chunks).delayElements(Duration.ofMillis(24));
    }

    private boolean isNaturalStreamBreak(int codePoint) {
        return Character.isWhitespace(codePoint) || "，。；！？、,.!?;:\n".indexOf(codePoint) >= 0;
    }

    private ReasonDecision parseDecision(String rawModelOutput) {
        String json = extractJson(rawModelOutput);
        if (!StringUtils.hasText(json)) {
            return new ReasonDecision(
                    "Model output is not JSON, fallback to finish.",
                    "finish",
                    Collections.emptyMap(),
                    emptyIfBlank(rawModelOutput),
                    List.of(),
                    List.of()
            );
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            String action = normalizeAction(node.path("action").asText("finish"));
            String thought = node.path("thought").asText("");
            String answer = node.path("answer").asText("");

            Map<String, Object> actionInput = objectMapper.convertValue(
                    node.path("action_input"),
                    new TypeReference<Map<String, Object>>() {
                    }
            );
            if (actionInput == null) {
                actionInput = Collections.emptyMap();
            }

            if (!List.of("query_school", "query_course", "add_course_reservation", "rag_search", "finish")
                    .contains(action)) {
                action = "finish";
            }

            return new ReasonDecision(thought, action, actionInput, answer, List.of(), List.of());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return new ReasonDecision(
                    "JSON parse failed, fallback to finish.",
                    "finish",
                    Collections.emptyMap(),
                    emptyIfBlank(rawModelOutput),
                    List.of(),
                    List.of()
            );
        }
    }

    private ReasonDecision fallbackDecision(String prompt) {
        String safePrompt = emptyIfBlank(prompt).toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(safePrompt)) {
            return new ReasonDecision(
                    "Planner failed and prompt is empty. Fallback to safe finish.",
                    "finish",
                    Collections.emptyMap(),
                    "当前请求内容为空，请补充问题后重试。",
                    List.of("source=fallback://input_validation, chunk=1"),
                    List.of("规则兜底：空问题时引导用户补充输入。")
            );
        }

        if (containsAny(safePrompt, "案情", "争议焦点", "裁判规则", "法规", "法条", "合同", "租赁",
                "民法典", "案例", "判决", "裁判", "case", "statute", "contract", "lease")) {
            return new ReasonDecision(
                    "Planner unavailable; fallback route to legal rag_search.",
                    "rag_search",
                    Map.of("query", prompt),
                    "",
                    List.of(),
                    List.of()
            );
        }

        if (containsAny(safePrompt, "校区", "campus")) {
            String answer = """
                    已识别为校区查询请求：可以返回校区列表，并按城市或课程类型做进一步筛选。
                    如需精确结果，请补充目标城市、课程方向或价格区间。
                    """;
            return new ReasonDecision(
                    "Planner unavailable; fallback to deterministic school-query answer.",
                    "finish",
                    Collections.emptyMap(),
                    answer.trim(),
                    List.of("source=fallback://school_query_flow, chunk=1"),
                    List.of("校区查询流程：先列出校区，再按城市/课程类型筛选。")
            );
        }

        if (containsAny(safePrompt, "课程预约", "预约字段", "预约需要", "联系方式", "姓名", "校区")) {
            String answer = """
                    课程预约建议至少包含这些字段：课程、姓名、联系方式、校区。
                    如果业务需要，还可以补充备注、预约时间和渠道来源。
                    """;
            return new ReasonDecision(
                    "Planner unavailable; fallback to deterministic reservation schema answer.",
                    "finish",
                    Collections.emptyMap(),
                    answer.trim(),
                    List.of("source=fallback://course_reservation_schema, chunk=1"),
                    List.of("预约字段模板：课程、姓名、联系方式、校区、备注(可选)。")
            );
        }

        if (containsAny(safePrompt, "风险提示", "合同审查", "风险规则", "risk")) {
            String answer = """
                    合同审查风险提示应优先回到文本依据和裁判规则，重点关注合同解除、违约责任、损失扩大、通知送达和证据留存。
                    如需精确研判，请上传合同文本、案例材料或指定适用法条范围。
                    """;
            return new ReasonDecision(
                    "Planner unavailable; fallback to deterministic legal-risk answer.",
                    "finish",
                    Collections.emptyMap(),
                    answer.trim(),
                    List.of("source=fallback://legal_contract_risk_guide, chunk=1"),
                    List.of("合同审查风险要点：解除、违约、损失扩大、通知送达、证据留存。")
            );
        }

        if (containsAny(safePrompt, "没有答案", "没有的内容", "知识库里没有", "上下文不足")) {
            String answer = """
                    当法律知识库没有匹配上下文时，我会明确说明“当前知识库依据不足”，并建议补充案例材料、法条范围或调整检索关键词。
                    我不会虚构法条、案号、裁判观点或引用来源。
                    """;
            return new ReasonDecision(
                    "Planner unavailable; fallback to legal hallucination-safe answer.",
                    "finish",
                    Collections.emptyMap(),
                    answer.trim(),
                    List.of("source=fallback://legal_no_context_policy, chunk=1"),
                    List.of("法律知识库无上下文策略：明确告知无匹配，不编造依据。")
            );
        }

        if (containsAny(safePrompt, "知识库", "引用", "来源", "pdf", "文档", "source")) {
            return new ReasonDecision(
                    "Planner unavailable; fallback route to rag_search.",
                    "rag_search",
                    Map.of("query", prompt),
                    "",
                    List.of(),
                    List.of()
            );
        }

        return new ReasonDecision(
                "Planner unavailable; fallback to generic safe answer.",
                "finish",
                Collections.emptyMap(),
                "当前规划器暂不可用，建议稍后重试或细化问题关键词。",
                List.of("source=fallback://planner_unavailable, chunk=1"),
                List.of("系统兜底：规划器异常时返回可执行提示。")
        );
    }

    private String extractJson(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return "";
        }
        return raw.substring(start, end + 1);
    }

    private ReactChatResponseVO success(String chatId,
                                        String answer,
                                        List<ReactTraceStepVO> trace,
                                        ModelRouter.ModelRouteDecision routeDecision) {
        List<Object> citations = extractTraceItems(trace, "citations");
        List<String> evidence = extractTraceStrings(trace, "evidence");
        return ReactChatResponseVO.builder()
                .ok(1)
                .msg("ok")
                .chatId(chatId)
                .answer(stripRawCitationFooter(answer))
                .citations(citations)
                .evidence(evidence)
                .routeProfile(routeDecision == null ? "" : routeDecision.profile())
                .routeReason(routeDecision == null ? "" : routeDecision.reason())
                .routeCostTier(routeDecision == null ? "" : routeDecision.costTier())
                .experimentKey(routeDecision == null ? "" : routeDecision.experimentKey())
                .experimentVariant(routeDecision == null ? "" : routeDecision.experimentVariant())
                .experimentBucket(routeDecision == null ? null : routeDecision.experimentBucket())
                .trace(trace)
                .build();
    }

    private String formatSse(String event, String data) {
        return "event: " + event + "\ndata: " + data + "\n\n";
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return "{\"message\":\"serialization_failed\"}";
        }
    }

    private String normalizeAction(String action) {
        if (!StringUtils.hasText(action)) {
            return "finish";
        }
        return action.trim().toLowerCase(Locale.ROOT);
    }

    private String appendContext(String origin, String action, Object observation) {
        StringBuilder builder = new StringBuilder(emptyIfBlank(origin));
        if (builder.length() > 0) {
            builder.append("\n");
        }
        builder.append("action=").append(action).append(", observation=").append(toJson(observation));
        return builder.toString();
    }

    private List<String> extractTraceStrings(List<ReactTraceStepVO> trace, String key) {
        if (trace == null || trace.isEmpty()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (ReactTraceStepVO step : trace) {
            if (step == null || !(step.getObservation() instanceof Map<?, ?> observation)) {
                continue;
            }
            Object raw = observation.get(key);
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    String normalized = emptyIfBlank(String.valueOf(item));
                    if (StringUtils.hasText(normalized)) {
                        values.add(normalized);
                    }
                }
            }
        }
        return List.copyOf(values);
    }

    private List<Object> extractTraceItems(List<ReactTraceStepVO> trace, String key) {
        if (trace == null || trace.isEmpty()) {
            return List.of();
        }
        List<Object> values = new ArrayList<>();
        Set<String> fingerprints = new LinkedHashSet<>();
        for (ReactTraceStepVO step : trace) {
            if (step == null || !(step.getObservation() instanceof Map<?, ?> observation)) {
                continue;
            }
            Object raw = observation.get(key);
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (item == null) {
                        continue;
                    }
                    String fingerprint = String.valueOf(item);
                    if (StringUtils.hasText(fingerprint) && fingerprints.add(fingerprint)) {
                        values.add(item);
                    }
                }
            }
        }
        return List.copyOf(values);
    }

    private String stripRawCitationFooter(String answer) {
        return emptyIfBlank(answer)
                .replaceAll("(?im)^\\s*\\[?\\d*\\]?\\s*source\\s*=.*(?:chunk|chunk_index)\\s*=.*$", "")
                .replaceAll("(?i)source\\s*=\\s*[^,，\\n]+[,，]\\s*(?:chunk|chunk_index)\\s*=\\s*[^\\s，,。；;]+", "")
                .trim();
    }

    private boolean hasStructuredAnswer(ReasonDecision decision) {
        return decision != null && LegalAnswerTemplate.containsAllSectionTitles(decision.answer());
    }

    private String emptyIfBlank(String value) {
        return StringUtils.hasText(value) ? value : "";
    }

    private boolean containsAny(String text, String... keywords) {
        if (!StringUtils.hasText(text) || keywords == null || keywords.length == 0) {
            return false;
        }
        for (String keyword : keywords) {
            if (StringUtils.hasText(keyword) && text.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private String currentTenantId() {
        return TenantContext.normalize(MDC.get(TenantContext.TENANT_REQUEST_ATTRIBUTE));
    }

    private void validateRequest(ReactChatRequestVO request) {
        if (request == null || !StringUtils.hasText(request.getPrompt())) {
            throw new IllegalArgumentException("prompt is required");
        }
        if (!StringUtils.hasText(request.getChatId())) {
            throw new IllegalArgumentException("chatId is required");
        }
    }

    private record ReasonDecision(String thought,
                                  String action,
                                  Map<String, Object> actionInput,
                                  String answer,
                                  List<String> citations,
                                  List<String> evidence) {
    }
}
