package com.enterprise.iqk.evaluation;

import com.enterprise.iqk.evaluation.vo.EvalMetricSummaryVO;
import com.enterprise.iqk.evaluation.vo.EvalResultVO;
import com.enterprise.iqk.evaluation.vo.EvalRunVO;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class EvaluationReportRenderer {

    public String render(EvalRunVO run) {
        List<String> lines = new ArrayList<>();
        lines.add("# LexScope 法律评测报告");
        lines.add("");
        lines.add("- 运行编号: `" + run.getRunId() + "`");
        lines.add("- 检查集编号: `" + run.getDatasetId() + "`");
        lines.add("- 资料库: `" + run.getTenantId() + "`");
        lines.add("- 模型档位: `" + run.getModelProfile() + "`");
        lines.add("- 运行状态: `" + run.getStatus() + "`");
        lines.add("- 生成时间: " + LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        lines.add("");
        lines.add("## 总体指标");
        lines.add("");
        lines.add("| 指标 | 数值 |");
        lines.add("| --- | ---: |");
        EvalMetricSummaryVO m = run.getMetrics();
        lines.add("| 总体得分 | " + pct(m.getRunScore()) + " |");
        lines.add("| 检索命中 | " + pct(m.getRetrievalHitRate()) + " |");
        lines.add("| 引用覆盖 | " + pct(m.getCitationCoverageRate()) + " |");
        lines.add("| 回答可靠性 | " + pct(m.getAnswerFaithfulnessScore()) + " |");
        lines.add("| 平均耗时 | " + String.format(Locale.ROOT, "%.1f ms", m.getAvgLatencyMs()) + " |");
        lines.add("| 失败率 | " + pct(m.getFailureRate()) + " |");
        lines.add("");
        lines.add("## 逐题结果");
        lines.add("");
        lines.add("| 问题编号 | 状态 | 得分 | 检索 | 引用 | 可靠性 | 耗时 |");
        lines.add("| --- | --- | ---: | ---: | ---: | ---: | ---: |");
        for (EvalResultVO result : run.getResults()) {
            lines.add("| `" + result.getCaseId() + "` | " + result.getStatus()
                    + " | " + pct(result.getScore())
                    + " | " + pct(result.getRetrievalHit())
                    + " | " + pct(result.getCitationCoverage())
                    + " | " + pct(result.getAnswerFaithfulness())
                    + " | " + result.getLatencyMs() + " ms |");
        }
        lines.add("");
        lines.add("## 说明");
        lines.add("");
        lines.add("本报告用于检查法律问答主链路的检索命中、引用覆盖、关键词覆盖、回答可靠性、失败率和耗时表现。");
        lines.add("");
        return String.join("\n", lines);
    }

    private String pct(double value) {
        return String.format(Locale.ROOT, "%.2f%%", value * 100.0);
    }
}
