package com.enterprise.iqk.agent.workflow;

import com.enterprise.iqk.agent.harness.AgentAction;
import com.enterprise.iqk.agent.harness.AgentHarnessService;
import com.enterprise.iqk.domain.IngestionJob;
import com.enterprise.iqk.domain.enums.IngestionJobStatus;
import com.enterprise.iqk.domain.vo.ReactChatRequestVO;
import com.enterprise.iqk.domain.vo.ReactChatResponseVO;
import com.enterprise.iqk.domain.vo.ReactTraceStepVO;
import com.enterprise.iqk.constants.LegalAnswerTemplate;
import com.enterprise.iqk.ingestion.IngestionService;
import com.enterprise.iqk.llm.ModelRouter;
import com.enterprise.iqk.security.TenantContext;
import com.enterprise.iqk.service.LegalInputTriageService;
import com.enterprise.iqk.service.LegalInputTriageService.LegalInputTriageResult;
import com.enterprise.iqk.service.LegalInputTriageService.LegalInputTriageType;
import com.enterprise.iqk.service.TenantCostService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Service
@RequiredArgsConstructor
public class WorkflowReactAgentService {

    private static final int MAX_STEPS = 6;
    private static final String FAST_ANSWER_SYSTEM =
            "你是法律智能问答助手，请用中文给出结构化、审慎、可追溯的初步法律研判。";
    private static final String FINAL_ANSWER_SYSTEM =
            "你是 LexScope Agent，请结合研判轨迹和观察信息给出专业、审慎、可追溯的民商法实务研判报告。";

    private final AgentWorkflowEngine workflowEngine;
    private final AgentHarnessService agentHarnessService;
    private final ChatClient chatClient;
    private final ModelRouter modelRouter;
    private final TenantCostService tenantCostService;
    private final IngestionService ingestionService;
    private final LegalInputTriageService legalInputTriageService;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public ReactChatResponseVO chat(ReactChatRequestVO request) {
        validateRequest(request);
        String tenantId = currentTenantId();
        long startedNs = System.nanoTime();

        AgentTaskRecord task = workflowEngine.startTask(
                tenantId, "REACT", request.getPrompt(),
                request.getModelProfile(), request.getChatId(), null);

        ModelRouter.ModelRouteDecision routeDecision = resolveRouteDecision(
                request.getModelProfile(), "react", request.getChatId(), tenantId);
        boolean hasUploadedLegalFile = hasUploadedLegalFile(tenantId, request.getChatId());
        LegalInputTriageResult triage = legalInputTriageService.triage(
                request.getPrompt(), hasUploadedLegalFile);

        if (!triage.shouldUseReportTemplate()) {
            try {
                String answer = fastAnswer(request, triage, routeDecision, tenantId);
                workflowEngine.completeTask(task.getTaskId(), WorkflowState.DONE, answer);
                workflowEngine.recordTaskMetrics("REACT", "DONE", elapsedMs(startedNs));
                return success(request.getChatId(), answer, List.of(), routeDecision, task.getTaskId());
            } catch (RuntimeException e) {
                workflowEngine.failTask(task.getTaskId(), e.getMessage());
                workflowEngine.recordTaskMetrics("REACT", "FAILED", elapsedMs(startedNs));
                throw e;
            }
        }

        List<ReactTraceStepVO> trace = new ArrayList<>();
        String rollingContext = "";

        try {
            if (hasUploadedLegalFile) {
                rollingContext = runUploadedFileSearchStep(request, tenantId, task.getTaskId(), trace, rollingContext);
            }

            for (int stepNum = trace.size() + 1; stepNum <= MAX_STEPS; stepNum++) {
                AgentStepRecord stepRecord = workflowEngine.startStep(
                        task.getTaskId(), "planner", stepNum,
                        Map.of("prompt", request.getPrompt(), "rollingContext", rollingContext));

                long stepStartNs = System.nanoTime();
                ReasonDecision decision = reason(request, rollingContext, trace, routeDecision, tenantId);

                if ("finish".equals(decision.action())) {
                    String answer = hasStructuredAnswer(decision)
                            ? decision.answer()
                            : summarizeAnswer(request, trace, rollingContext, routeDecision, tenantId);
                    Map<String, Object> obs = new LinkedHashMap<>();
                    obs.put("status", "completed");
                    obs.put("citations", decision.citations() != null ? decision.citations() : List.of());
                    obs.put("evidence", decision.evidence() != null ? decision.evidence() : List.of());

                    trace.add(buildTraceStep(stepNum, decision, obs));
                    workflowEngine.completeStep(stepRecord.getStepId(), "COMPLETED",
                            Map.of("answer", answer), obs,
                            decision.thought(), "finish", decision.actionInput(),
                            0, 0, elapsedMs(stepStartNs), null);
                    workflowEngine.completeTask(task.getTaskId(), WorkflowState.DONE, answer);
                    workflowEngine.recordTaskMetrics("REACT", "DONE", elapsedMs(startedNs));
                    return success(request.getChatId(), answer, trace, routeDecision, task.getTaskId());
                }

                workflowEngine.transitionStatus(task.getTaskId(),
                        mapToWorkflowState(stepNum), mapToWorkflowState(stepNum + 1));

                Object observation = executeAction(request, decision.action(), decision.actionInput(), tenantId,
                        task.getTaskId(), stepRecord.getStepId());
                trace.add(buildTraceStep(stepNum, decision, observation));
                workflowEngine.completeStep(stepRecord.getStepId(), "COMPLETED",
                        null, observation,
                        decision.thought(), decision.action(), decision.actionInput(),
                        0, 0, elapsedMs(stepStartNs), null);

                rollingContext = appendContext(rollingContext, decision.action(), observation);
            }

            String answer = summarizeAnswer(request, trace, rollingContext, routeDecision, tenantId);
            workflowEngine.completeTask(task.getTaskId(), WorkflowState.DONE, answer);
            workflowEngine.recordTaskMetrics("REACT", "DONE", elapsedMs(startedNs));
            return success(request.getChatId(), answer, trace, routeDecision, task.getTaskId());

        } catch (RuntimeException e) {
            workflowEngine.failTask(task.getTaskId(), e.getMessage());
            workflowEngine.recordTaskMetrics("REACT", "FAILED", elapsedMs(startedNs));
            throw e;
        }
    }

    public Flux<String> stream(ReactChatRequestVO request) {
        long startedNs = System.nanoTime();
        AtomicReference<Long> firstTokenMs = new AtomicReference<>(null);
        AtomicReference<String> outcomeRef = new AtomicReference<>("error");

        return Flux.defer(() -> {
            validateRequest(request);
            String tenantId = currentTenantId();

            AgentTaskRecord task = workflowEngine.startTask(
                    tenantId, "REACT_STREAM", request.getPrompt(),
                    request.getModelProfile(), request.getChatId(), null);

            ModelRouter.ModelRouteDecision routeDecision = resolveRouteDecision(
                    request.getModelProfile(), "react", request.getChatId(), tenantId);
            boolean hasUploadedLegalFile = hasUploadedLegalFile(tenantId, request.getChatId());
            LegalInputTriageResult triage = legalInputTriageService.triage(
                    request.getPrompt(), hasUploadedLegalFile);

            if (!triage.shouldUseReportTemplate()) {
                return streamFastAnswer(request, triage, routeDecision, tenantId,
                        task.getTaskId(), startedNs, firstTokenMs, outcomeRef);
            }

            List<ReactTraceStepVO> trace = new ArrayList<>();
            String rollingContext = "";
            String directAnswer = "";

            if (hasUploadedLegalFile) {
                rollingContext = runUploadedFileSearchStep(request, tenantId, task.getTaskId(), trace, rollingContext);
            }

            for (int stepNum = trace.size() + 1; stepNum <= MAX_STEPS; stepNum++) {
                AgentStepRecord stepRecord = workflowEngine.startStep(
                        task.getTaskId(), "planner", stepNum,
                        Map.of("prompt", request.getPrompt()));

                long stepStartNs = System.nanoTime();
                ReasonDecision decision = reason(request, rollingContext, trace, routeDecision, tenantId);

                if ("finish".equals(decision.action())) {
                    Map<String, Object> obs = new LinkedHashMap<>();
                    obs.put("status", "completed");
                    trace.add(buildTraceStep(stepNum, decision, obs));
                    directAnswer = hasStructuredAnswer(decision) ? emptyIfBlank(decision.answer()) : "";
                    workflowEngine.completeStep(stepRecord.getStepId(), "COMPLETED",
                            Map.of("answer", directAnswer), obs,
                            decision.thought(), "finish", decision.actionInput(),
                            0, 0, elapsedMs(stepStartNs), null);
                    break;
                }

                Object observation = executeAction(request, decision.action(), decision.actionInput(), tenantId,
                        task.getTaskId(), stepRecord.getStepId());
                trace.add(buildTraceStep(stepNum, decision, observation));
                workflowEngine.completeStep(stepRecord.getStepId(), "COMPLETED",
                        null, observation,
                        decision.thought(), decision.action(), decision.actionInput(),
                        0, 0, elapsedMs(stepStartNs), null);
                rollingContext = appendContext(rollingContext, decision.action(), observation);
            }

            Flux<String> traceFlux = Flux.fromIterable(trace)
                    .map(step -> formatSse("trace", toJson(step)));

            StringBuilder answerBuilder = new StringBuilder();
            Flux<String> answerFlux = StringUtils.hasText(directAnswer)
                    ? streamAnswerChunks(directAnswer)
                    : callModelStream(
                    FINAL_ANSWER_SYSTEM,
                    buildFinalPrompt(request, trace, rollingContext),
                    routeDecision, tenantId, "react_final");

            Flux<String> tokenFlux = answerFlux
                    .map(token -> {
                        if (firstTokenMs.get() == null) {
                            firstTokenMs.set(elapsedMs(startedNs));
                        }
                        answerBuilder.append(token);
                        return formatSse("token", toJson(Map.of("token", token)));
                    });

            String finalTaskId = task.getTaskId();
            return Flux.concat(traceFlux, tokenFlux)
                    .concatWith(Flux.defer(() -> {
                        if (firstTokenMs.get() == null) {
                            firstTokenMs.set(elapsedMs(startedNs));
                        }
                        String answer = answerBuilder.toString();
                        ReactChatResponseVO response = success(
                                request.getChatId(), answer, trace, routeDecision, finalTaskId);
                        workflowEngine.completeTask(finalTaskId, WorkflowState.DONE, answer);
                        outcomeRef.set("success");
                        return Flux.just(formatSse("done", toJson(response)));
                    }));
        })
                .onErrorResume(ex -> {
                    String message = StringUtils.hasText(ex.getMessage())
                            ? ex.getMessage() : "stream failed";
                    return Flux.just(formatSse("error", toJson(Map.of("message", message))));
                })
                .doFinally(signal -> recordStreamMetrics(startedNs, firstTokenMs.get(), outcomeRef.get()));
    }

    // ── Reason / Action / Summarize (same logic, now with engine) ──

    private ReasonDecision reason(ReactChatRequestVO request,
                                  String rollingContext,
                                  List<ReactTraceStepVO> trace,
                                  ModelRouter.ModelRouteDecision routeDecision,
                                  String tenantId) {
        String planningPrompt = "You are a ReAct planner for LexScope Agent, a civil and commercial law case analysis and regulation retrieval assistant.%nPrefer rag_search when the user asks about cases, statutes, contracts, legal rules, citations, PDF documents, or knowledge base evidence.%nYou must choose exactly one action for the next step.%nIf you choose finish for a legal answer, the answer field must follow the fixed Chinese legal report structure below; otherwise leave answer empty and let the final writer draft it.%n%nFixed legal report requirements:%n%s%n%nAllowed actions:%n- query_school%n- query_course%n- add_course_reservation%n- rag_search%n- finish%n%nReturn JSON only:%n{%n  \"thought\": \"short reasoning\",%n  \"action\": \"one action from list\",%n  \"action_input\": {\"key\":\"value\"},%n  \"answer\": \"only provide when action is finish\"%n}%n%nUser question:%n%s%n%nRolling context:%n%s%n%nExisting trace:%n%s%n".formatted(LegalAnswerTemplate.finalAnswerInstruction(), request.getPrompt(), emptyIfBlank(rollingContext), toJson(trace));

        try {
            String raw = callModel("You are strict JSON ReAct planner. Return valid JSON only.",
                    planningPrompt, routeDecision, tenantId, "react_planner");
            return parseDecision(raw);
        } catch (RuntimeException ex) {
            return fallbackDecision(request.getPrompt());
        }
    }

    private boolean hasUploadedLegalFile(String tenantId, String chatId) {
        if (!StringUtils.hasText(chatId)) {
            return false;
        }
        try {
            return ingestionService.listByChatId(tenantId, chatId, 20)
                    .stream()
                    .map(IngestionJob::getStatus)
                    .anyMatch(status -> status != null && status != IngestionJobStatus.FAILED);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String runUploadedFileSearchStep(ReactChatRequestVO request,
                                             String tenantId,
                                             String taskId,
                                             List<ReactTraceStepVO> trace,
                                             String rollingContext) {
        int stepNum = trace.size() + 1;
        Map<String, Object> actionInput = new LinkedHashMap<>();
        actionInput.put("query", request.getPrompt());
        ReasonDecision decision = new ReasonDecision(
                "Current chat has uploaded legal material; retrieve it before answering.",
                "rag_search",
                actionInput,
                "",
                List.of(),
                List.of());

        AgentStepRecord stepRecord = workflowEngine.startStep(
                taskId,
                "rag_search",
                stepNum,
                Map.of("prompt", request.getPrompt(), "uploadedMaterial", true));

        long stepStartNs = System.nanoTime();
        Object observation = executeAction(request, decision.action(), decision.actionInput(), tenantId,
                taskId, stepRecord.getStepId());
        trace.add(buildTraceStep(stepNum, decision, observation));
        workflowEngine.completeStep(stepRecord.getStepId(), "COMPLETED",
                null, observation,
                decision.thought(), decision.action(), decision.actionInput(),
                0, 0, elapsedMs(stepStartNs), null);
        return appendContext(rollingContext, decision.action(), observation);
    }

    private Map<String, Object> executeAction(ReactChatRequestVO request,
                                              String action,
                                              Map<String, Object> actionInput,
                                              String tenantId,
                                              String taskId,
                                              String stepId) {
        return agentHarnessService.execute(new AgentAction(
                action,
                actionInput,
                request.getPrompt(),
                tenantId,
                request.getChatId(),
                request.getModelProfile(),
                taskId,
                stepId
        )).toMap();
    }

    private String fastAnswer(ReactChatRequestVO request,
                              LegalInputTriageResult triage,
                              ModelRouter.ModelRouteDecision routeDecision,
                              String tenantId) {
        String answer = callModel(
                FAST_ANSWER_SYSTEM,
                buildFastAnswerPrompt(request, triage),
                routeDecision,
                tenantId,
                "react_fast"
        );
        return StringUtils.hasText(answer) ? answer : "当前未能生成答案，请稍后重试。";
    }

    private Flux<String> streamFastAnswer(ReactChatRequestVO request,
                                          LegalInputTriageResult triage,
                                          ModelRouter.ModelRouteDecision routeDecision,
                                          String tenantId,
                                          String taskId,
                                          long startedNs,
                                          AtomicReference<Long> firstTokenMs,
                                          AtomicReference<String> outcomeRef) {
        StringBuilder answerBuilder = new StringBuilder();
        return callModelStream(
                FAST_ANSWER_SYSTEM,
                buildFastAnswerPrompt(request, triage),
                routeDecision,
                tenantId,
                "react_fast"
        )
                .map(token -> {
                    if (firstTokenMs.get() == null) {
                        firstTokenMs.set(elapsedMs(startedNs));
                    }
                    answerBuilder.append(token);
                    return formatSse("token", toJson(Map.of("token", token)));
                })
                .concatWith(Flux.defer(() -> {
                    if (firstTokenMs.get() == null) {
                        firstTokenMs.set(elapsedMs(startedNs));
                    }
                    String answer = answerBuilder.toString();
                    ReactChatResponseVO response = success(request.getChatId(), answer, List.of(), routeDecision, taskId);
                    workflowEngine.completeTask(taskId, WorkflowState.DONE, answer);
                    outcomeRef.set("success");
                    return Flux.just(formatSse("done", toJson(response)));
                }));
    }

    private String buildFastAnswerPrompt(ReactChatRequestVO request, LegalInputTriageResult triage) {
        if (triage != null
                && (triage.type() == LegalInputTriageType.INVALID_INPUT
                || triage.type() == LegalInputTriageType.OFF_TOPIC)) {
            return """
                    用户输入:
                    %s

                    请用 1-3 句中文自然回应。
                    如果输入是乱码、随机字符、纯符号或无法识别的问题，请说明没有识别到有效法律问题，并请用户补充案情、合同内容、争议点或具体法律问题。
                    如果输入是问候或明显偏离法律场景，请简短回应，并说明你可以处理合同、租赁、借款、买卖、公司股权等民商事法律问题。
                    不要输出“实务研判报告”，不要使用 11 段报告标题。
                    不得编造法条、案例编号、法院名称、裁判观点或引用来源。
                    """.formatted(emptyIfBlank(request.getPrompt()));
        }
        return """
                用户问题:
                %s

                请直接回答这个普通或宽泛法律问题，用 4-8 句中文给出轻量但有实质内容的初步分析。
                如果用户问“日常需要注意哪些法律问题”“有什么风险”“要注意什么”这类宽泛问题，必须先列出常见场景和风险点，例如合同、消费、租房、劳动、借贷、侵权责任、证据保存和争议解决。
                如果事实不足，也必须先说明一般风险、常见判断因素或处理思路，再在末尾提示用户补充哪些事实会影响具体判断。
                不要只回复“请补充具体案情”“请补充材料”或同义的单纯澄清话术。
                不要输出“实务研判报告”，不要使用 11 段报告标题。
                不得编造法条、案例编号、法院名称、裁判观点或引用来源。
                """.formatted(emptyIfBlank(request.getPrompt()));
    }

    private String summarizeAnswer(ReactChatRequestVO request, List<ReactTraceStepVO> trace,
                                    String rollingContext, ModelRouter.ModelRouteDecision routeDecision,
                                    String tenantId) {
        String finalPrompt = buildFinalPrompt(request, trace, rollingContext);
        try {
            String answer = callModel(FINAL_ANSWER_SYSTEM,
                    finalPrompt, routeDecision, tenantId, "react_final");
            if (StringUtils.hasText(answer)) {
                return answer;
            }
        } catch (RuntimeException ignored) {
        }
        return "当前未能生成最终答案，请稍后重试。";
    }

    private String buildFinalPrompt(ReactChatRequestVO request,
                                     List<ReactTraceStepVO> trace, String rollingContext) {
        return """
                用户问题:
                %s

                研判轨迹:
                %s

                观察上下文:
                %s

                可用引用来源:
                %s

                请输出最终中文答案，默认按固定“实务研判报告”结构组织。即使依据不足，也保留对应标题并明确说明“当前知识库依据不足”。
                如果上方存在可用引用来源，涉及资料事实、规范依据或风险判断的句子要使用对应编号，例如 [1]、[2]；不要编造清单之外的编号或来源。
                如果没有可用引用来源，“引用来源”段只能说明“当前知识库依据不足，暂无可引用来源”。

                %s
                """.formatted(
                request.getPrompt(),
                toJson(trace),
                emptyIfBlank(rollingContext),
                citationPromptContext(trace),
                LegalAnswerTemplate.finalAnswerInstruction());
    }

    // ── Helpers (delegated from original ReactAgentService) ──────

    private ReactTraceStepVO buildTraceStep(int step, ReasonDecision d, Object obs) {
        return ReactTraceStepVO.builder()
                .step(step).thought(d.thought()).action(d.action())
                .actionInput(d.actionInput()).observation(obs).build();
    }

    private ReactChatResponseVO success(String chatId, String answer,
                                         List<ReactTraceStepVO> trace,
                                         ModelRouter.ModelRouteDecision routeDecision,
                                         String taskId) {
        List<Object> citations = realCitationItems(extractTraceItems(trace, "citations"));
        List<String> evidence = realEvidenceStrings(extractTraceStrings(trace, "evidence"));
        String cleanedAnswer = ensureCitationMarkers(stripRawCitationFooter(answer), citations);
        return ReactChatResponseVO.builder()
                .ok(1).msg("ok").chatId(chatId)
                .answer(cleanedAnswer)
                .citations(citations).evidence(evidence)
                .routeProfile(routeDecision == null ? "" : routeDecision.profile())
                .routeReason(routeDecision == null ? "" : routeDecision.reason())
                .routeCostTier(routeDecision == null ? "" : routeDecision.costTier())
                .experimentKey(routeDecision == null ? "" : routeDecision.experimentKey())
                .experimentVariant(routeDecision == null ? "" : routeDecision.experimentVariant())
                .experimentBucket(routeDecision == null ? null : routeDecision.experimentBucket())
                .trace(trace)
                .build();
    }

    private ModelRouter.ModelRouteDecision resolveRouteDecision(String profile, String endpoint,
                                                                 String subjectKey, String tenantId) {
        return modelRouter.resolve(profile, endpoint, tenantId, subjectKey);
    }

    private String callModel(String system, String user, ModelRouter.ModelRouteDecision decision,
                              String tenantId, String endpointTag) {
        long inputTokens = tenantCostService.estimateTokens(system)
                + tenantCostService.estimateTokens(user);
        tenantCostService.assertBudget(tenantId, decision.costTier(), inputTokens, 600);
        String output = chatClient.prompt()
                .options(ChatOptions.builder().model(decision.model()).build())
                .system(system).user(user).call().content();
        long outputTokens = tenantCostService.estimateTokens(output);
        tenantCostService.recordUsage(tenantId, decision.costTier(), inputTokens, outputTokens, endpointTag);
        return output;
    }

    private Flux<String> callModelStream(String system, String user,
                                          ModelRouter.ModelRouteDecision decision,
                                          String tenantId, String endpointTag) {
        long inputTokens = tenantCostService.estimateTokens(system)
                + tenantCostService.estimateTokens(user);
        tenantCostService.assertBudget(tenantId, decision.costTier(), inputTokens, 600);
        StringBuilder collector = new StringBuilder();
        AtomicBoolean recorded = new AtomicBoolean(false);
        return chatClient.prompt()
                .options(ChatOptions.builder().model(decision.model()).build())
                .system(system).user(user).stream().content()
                .doOnNext(collector::append)
                .doFinally(sig -> {
                    if (!recorded.compareAndSet(false, true)) {
                        return;
                    }
                    long out = tenantCostService.estimateTokens(collector.toString());
                    tenantCostService.recordUsage(tenantId, decision.costTier(), inputTokens, out, endpointTag);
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

    private WorkflowState mapToWorkflowState(int step) {
        return switch (step) {
            case 1 -> WorkflowState.SEARCHING;
            case 2 -> WorkflowState.RETRIEVING;
            case 3 -> WorkflowState.JUDGING;
            case 4 -> WorkflowState.REFLECTING;
            default -> WorkflowState.WRITING;
        };
    }

    // ── Delegated helpers (same as original ReactAgentService) ───

    private ReasonDecision parseDecision(String raw) {
        String json = extractJson(raw);
        if (!StringUtils.hasText(json)) {
            return new ReasonDecision("Fallback to finish.", "finish",
                    Collections.emptyMap(), emptyIfBlank(raw), List.of(), List.of());
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            String action = normalizeAction(node.path("action").asText("finish"));
            Map<String, Object> input = objectMapper.convertValue(
                    node.path("action_input"), new TypeReference<Map<String, Object>>() {});
            if (input == null) {
                input = Collections.emptyMap();
            }
            if (!List.of("query_school", "query_course", "add_course_reservation", "rag_search", "finish")
                    .contains(action)) action = "finish";
            return new ReasonDecision(node.path("thought").asText(""),
                    action, input, node.path("answer").asText(""), List.of(), List.of());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return new ReasonDecision("Parse failed.", "finish",
                    Collections.emptyMap(), emptyIfBlank(raw), List.of(), List.of());
        }
    }

    private ReasonDecision fallbackDecision(String prompt) {
        String safe = emptyIfBlank(prompt).toLowerCase(Locale.ROOT);
        if (!StringUtils.hasText(safe)) {
            return new ReasonDecision("Empty prompt.", "finish", Collections.emptyMap(),
                    "当前请求内容为空，请补充问题后重试。",
                    List.of(),
                    List.of());
        }
        if (containsAny(safe, "案情", "争议焦点", "裁判规则", "法规", "法条", "合同", "租赁",
                "民法典", "案例", "判决", "裁判", "case", "statute", "contract", "lease")) {
            return new ReasonDecision("Fallback legal rag.", "rag_search",
                    Map.of("query", prompt), "", List.of(), List.of());
        }
        if (containsAny(safe, "校区", "campus")) {
            return new ReasonDecision("Fallback school query.", "finish", Collections.emptyMap(),
                    "已识别为校区查询请求：可以返回校区列表，并按城市或课程类型做进一步筛选。",
                    List.of(),
                    List.of());
        }
        if (containsAny(safe, "课程预约", "预约字段", "预约需要", "联系方式", "姓名")) {
            return new ReasonDecision("Fallback reservation.", "finish", Collections.emptyMap(),
                    "课程预约建议至少包含：课程、姓名、联系方式、校区。",
                    List.of(),
                    List.of());
        }
        if (containsAny(safe, "知识库", "引用", "来源", "pdf", "文档", "source")) {
            return new ReasonDecision("Fallback rag.", "rag_search",
                    Map.of("query", prompt), "", List.of(), List.of());
        }
        return new ReasonDecision("Generic fallback.", "finish", Collections.emptyMap(),
                "当前规划器暂不可用，建议稍后重试或细化问题关键词。",
                List.of(),
                List.of());
    }

    private String extractJson(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        return (start < 0 || end <= start) ? "" : raw.substring(start, end + 1);
    }

    private List<String> extractTraceStrings(List<ReactTraceStepVO> trace, String key) {
        if (trace == null || trace.isEmpty()) {
            return List.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (ReactTraceStepVO step : trace) {
            if (!(step.getObservation() instanceof Map<?, ?> obs)) {
                continue;
            }
            Object raw = obs.get(key);
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    String s = emptyIfBlank(String.valueOf(item));
                    if (StringUtils.hasText(s)) {
                        values.add(s);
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

    private List<Object> realCitationItems(List<Object> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) {
            return List.of();
        }
        List<Object> values = new ArrayList<>();
        Set<String> fingerprints = new LinkedHashSet<>();
        for (Object item : rawItems) {
            if (!isRealCitationItem(item)) {
                continue;
            }
            String fingerprint = toJson(item);
            if (StringUtils.hasText(fingerprint) && fingerprints.add(fingerprint)) {
                values.add(item);
            }
        }
        return List.copyOf(values);
    }

    private List<String> realEvidenceStrings(List<String> rawItems) {
        if (rawItems == null || rawItems.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String item : rawItems) {
            String normalized = emptyIfBlank(item).trim();
            if (!StringUtils.hasText(normalized)
                    || normalized.contains("fallback://")
                    || normalized.contains("规则兜底")
                    || normalized.contains("系统兜底")
                    || normalized.startsWith(LegalAnswerTemplate.INSUFFICIENT_EVIDENCE_NOTICE)) {
                continue;
            }
            values.add(normalized);
        }
        return List.copyOf(new LinkedHashSet<>(values));
    }

    private boolean isRealCitationItem(Object item) {
        if (item == null || item instanceof String) {
            return false;
        }
        Map<String, Object> record = citationRecord(item);
        String source = firstText(record, "source", "fileName", "file_name", "title");
        String snippet = firstText(record, "snippet", "excerpt");
        if (containsFallbackMarker(source) || containsFallbackMarker(snippet)) {
            return false;
        }
        return StringUtils.hasText(source) || StringUtils.hasText(snippet);
    }

    private String citationPromptContext(List<ReactTraceStepVO> trace) {
        List<Object> citations = realCitationItems(extractTraceItems(trace, "citations"));
        if (citations.isEmpty()) {
            return "暂无结构化引用来源。";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < citations.size(); i++) {
            Map<String, Object> record = citationRecord(citations.get(i));
            int index = positiveInt(record.get("index"), i + 1);
            String fileName = firstText(record, "fileName", "file_name", "title", "source");
            String snippet = cleanCitationText(firstText(record, "snippet", "excerpt"));
            String page = firstText(record, "pageNumber", "page_number", "page");
            builder.append('[').append(index).append("] ");
            builder.append(StringUtils.hasText(fileName) ? fileName : "未知文件");
            if (StringUtils.hasText(page)) {
                builder.append("，页码: 第 ").append(page.replaceAll("[^0-9]", "")).append(" 页");
            }
            if (StringUtils.hasText(snippet)) {
                builder.append("，摘要: ").append(snippet);
            }
            if (i < citations.size() - 1) {
                builder.append('\n');
            }
        }
        return builder.toString();
    }

    private Map<String, Object> citationRecord(Object item) {
        if (item instanceof Map<?, ?> map) {
            Map<String, Object> record = new LinkedHashMap<>();
            map.forEach((key, value) -> {
                if (key != null) {
                    record.put(String.valueOf(key), value);
                }
            });
            return record;
        }
        try {
            Map<String, Object> record = objectMapper.convertValue(
                    item, new TypeReference<Map<String, Object>>() {});
            return record == null ? Map.of() : record;
        } catch (IllegalArgumentException ex) {
            return Map.of();
        }
    }

    private String firstText(Map<String, Object> record, String... keys) {
        if (record == null || keys == null) {
            return "";
        }
        for (String key : keys) {
            Object value = record.get(key);
            String text = value == null ? "" : String.valueOf(value).trim();
            if (StringUtils.hasText(text)) {
                return text;
            }
        }
        return "";
    }

    private int positiveInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            String digits = String.valueOf(value).replaceAll("[^0-9]", "");
            if (!StringUtils.hasText(digits)) {
                return fallback;
            }
            int parsed = Integer.parseInt(digits);
            return parsed > 0 ? parsed : fallback;
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private boolean containsFallbackMarker(String value) {
        return emptyIfBlank(value).toLowerCase(Locale.ROOT).contains("fallback://");
    }

    private String cleanCitationText(String value) {
        return emptyIfBlank(value)
                .replaceAll("(?i)\\b(?:tenant_id|chat_id|job_id|source_type|chunk_index|page_number|pageNumber|page_index|distance)\\s*[:=]\\s*[^\\s,，;；]+", " ")
                .replaceAll("(?i)\\b(?:source|chunk|chunk_index)\\s*=\\s*[^\\s,，;；]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String ensureCitationMarkers(String answer, List<Object> citations) {
        String cleaned = emptyIfBlank(answer).trim();
        if (!StringUtils.hasText(cleaned) || citations == null || citations.isEmpty()
                || cleaned.matches("(?s).*\\[[1-9][0-9]*].*")) {
            return cleaned;
        }
        StringBuilder markers = new StringBuilder();
        for (int i = 0; i < citations.size(); i++) {
            int index = positiveInt(citationRecord(citations.get(i)).get("index"), i + 1);
            if (markers.length() > 0) {
                markers.append(' ');
            }
            markers.append('[').append(index).append(']');
        }
        return cleaned + "\n\n引用来源详见下方参考来源卡片 " + markers + "。";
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

    private String formatSse(String event, String data) {
        return "event: " + event + "\ndata: " + data + "\n\n";
    }

    private String toJson(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception e) { return "{\"message\":\"serialization_failed\"}"; }
    }

    private String appendContext(String origin, String action, Object observation) {
        StringBuilder sb = new StringBuilder(emptyIfBlank(origin));
        if (sb.length() > 0) {
            sb.append("\n");
        }
        sb.append("action=").append(action).append(", observation=").append(toJson(observation));
        return sb.toString();
    }

    private void recordStreamMetrics(long startedNs, Long firstTokenMs, String outcome) {
        long total = elapsedMs(startedNs);
        Timer.builder("react.stream.total.latency").tag("outcome", outcome)
                .publishPercentileHistogram().register(meterRegistry)
                .record(total, TimeUnit.MILLISECONDS);
        if (firstTokenMs != null) {
            Timer.builder("react.stream.first_token.latency").tag("outcome", outcome)
                    .publishPercentileHistogram().register(meterRegistry)
                    .record(firstTokenMs, TimeUnit.MILLISECONDS);
        }
        Counter.builder("react.stream.requests").tag("outcome", outcome)
                .register(meterRegistry).increment();
    }

    // ── Trivial delegates ──────────────────────────────────────────

    private String normalizeAction(String a) {
        return (!StringUtils.hasText(a)) ? "finish" : a.trim().toLowerCase(Locale.ROOT);
    }
    private long elapsedMs(long startedNs) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNs);
    }
    private String emptyIfBlank(String v) {
        return StringUtils.hasText(v) ? v : "";
    }
    private boolean containsAny(String text, String... keywords) {
        if (!StringUtils.hasText(text) || keywords == null) {
            return false;
        }
        for (String kw : keywords) {
            if (StringUtils.hasText(kw) && text.contains(kw.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
    private String currentTenantId() {
        return TenantContext.normalize(MDC.get(TenantContext.TENANT_REQUEST_ATTRIBUTE));
    }
    private void validateRequest(ReactChatRequestVO r) {
        if (r == null || !StringUtils.hasText(r.getPrompt())) {
            throw new IllegalArgumentException("prompt is required");
        }
        if (!StringUtils.hasText(r.getChatId())) {
            throw new IllegalArgumentException("chatId is required");
        }
    }

    private record ReasonDecision(String thought, String action,
                                   Map<String, Object> actionInput, String answer,
                                   List<String> citations, List<String> evidence) {}
}
