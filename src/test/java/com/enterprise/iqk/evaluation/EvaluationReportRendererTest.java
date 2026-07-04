package com.enterprise.iqk.evaluation;

import com.enterprise.iqk.evaluation.vo.EvalMetricSummaryVO;
import com.enterprise.iqk.evaluation.vo.EvalResultVO;
import com.enterprise.iqk.evaluation.vo.EvalRunVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluationReportRendererTest {

    private final EvaluationReportRenderer renderer = new EvaluationReportRenderer();

    @Test
    void rendersChineseLegalEvaluationReport() {
        EvalRunVO run = EvalRunVO.builder()
                .runId("eval-run-demo")
                .datasetId("eval-ds-demo")
                .tenantId("public")
                .modelProfile("balanced")
                .status("SUCCESS")
                .metrics(EvalMetricSummaryVO.builder()
                        .runScore(0.85)
                        .retrievalHitRate(1.0)
                        .citationCoverageRate(0.75)
                        .answerFaithfulnessScore(0.8)
                        .avgLatencyMs(1234.0)
                        .failureRate(0.0)
                        .build())
                .results(List.of(EvalResultVO.builder()
                        .caseId("civil_contract_risk_001")
                        .status("SUCCESS")
                        .score(0.85)
                        .retrievalHit(1.0)
                        .citationCoverage(0.75)
                        .answerFaithfulness(0.8)
                        .latencyMs(1234L)
                        .build()))
                .build();

        String report = renderer.render(run);

        assertThat(report).contains("# LexScope 法律评测报告");
        assertThat(report).contains("## 总体指标");
        assertThat(report).contains("## 逐题结果");
        assertThat(report).contains("civil_contract_risk_001");
    }
}
