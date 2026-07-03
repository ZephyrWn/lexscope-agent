package com.enterprise.iqk.constants;

import java.util.List;

public final class LegalAnswerTemplate {

    public static final String INSUFFICIENT_EVIDENCE_NOTICE = "当前知识库依据不足";

    public static final String DISCLAIMER =
            "本回答仅供初步法律研判参考，不替代执业律师结合完整材料出具的正式法律意见。";

    public static final List<String> SECTION_TITLES = List.of(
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

    public static final String STRUCTURE = """
            【固定回答结构】
            请尽量按以下 11 个二级标题顺序输出，标题名称保持一致：
            1. 问题概括
            2. 案件事实要素
            3. 法律关系与请求基础
            4. 争议焦点
            5. 规范依据
            6. 类案规则
            7. 法律分析
            8. 初步结论
            9. 证据与风险提示
            10. 引用来源
            11. 免责声明
            """;

    public static final String RULES = """
            【法律回答规则】
            - 不得编造法条、案例编号、法院名称、裁判观点或引用来源。
            - 如果知识库、上传资料或给定上下文没有充分依据，必须在相关段落明确写出“当前知识库依据不足”。
            - 规范依据、类案规则和引用来源只能来自已给定、已检索或可确认的内容；不确定时说明依据不足，不要猜测。
            - 法律分析部分按照“事实—规范—构成要件—结论”的方式展开。
            - 初步结论保持谨慎，使用“倾向于”“通常需要”“仍需结合”“可能”等表达，避免绝对化判断。
            - 正文可以使用 [1][2] 指向已有引用，但不要输出 source、chunk、chunk_index、tenant_id、distance 等调试字段。
            - “引用来源”段不得编造来源；有结构化引用卡片时可写“详见下方参考来源卡片”，没有来源时写“当前知识库依据不足，暂无可引用来源”。
            - “免责声明”段写明：本回答仅供初步法律研判参考，不替代执业律师正式法律意见。
            """;

    public static final String FULL = STRUCTURE + "\n" + RULES;

    private LegalAnswerTemplate() {
    }

    public static String finalAnswerInstruction() {
        return FULL;
    }

    public static boolean containsAllSectionTitles(String answer) {
        if (answer == null || answer.isBlank()) {
            return false;
        }
        return SECTION_TITLES.stream().allMatch(answer::contains);
    }

    public static String insufficientEvidenceAnswer(String prompt) {
        String issue = prompt == null || prompt.isBlank() ? "用户尚未提供明确问题。" : prompt.trim();
        return """
                ## 1. 问题概括
                %s

                ## 2. 案件事实要素
                当前知识库依据不足，尚未检索到可用于确认案件事实的资料。

                ## 3. 法律关系与请求基础
                当前知识库依据不足，暂不能稳定判断具体法律关系、请求权基础或抗辩路径。

                ## 4. 争议焦点
                当前知识库依据不足，暂不能从材料中提炼确定争议焦点。

                ## 5. 规范依据
                当前知识库依据不足，暂不能确认可直接引用的具体规范依据。

                ## 6. 类案规则
                当前知识库依据不足，暂未检索到可引用的类案规则。

                ## 7. 法律分析
                事实—规范—构成要件—结论的分析需要完整事实、合同或裁判材料支撑。当前知识库依据不足，不能作出稳定研判。

                ## 8. 初步结论
                在现有资料不足的情况下，暂不宜给出确定性结论。建议补充合同、判决书、交易凭证、沟通记录或明确适用法条范围后再分析。

                ## 9. 证据与风险提示
                需要优先补充能够证明事实发生、权利义务内容、履行状态、违约或损害后果的材料；在材料不足时直接下结论存在误判风险。

                ## 10. 引用来源
                当前知识库依据不足，暂无可引用来源。

                ## 11. 免责声明
                %s
                """.formatted(issue, DISCLAIMER).trim();
    }
}
