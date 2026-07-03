package com.enterprise.iqk.domain.vo;

import com.enterprise.iqk.rag.RagAnswerService;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class LegalAnalysisResponseVO {
    private String issue;
    private List<String> facts;
    private List<String> legalRelations;
    private List<String> requestBasis;
    private List<String> disputeFocus;
    private List<String> legalBasis;
    private List<String> caseRules;
    private String analysis;
    private String conclusion;
    private List<String> evidenceRisks;
    private List<RagAnswerService.CitationReference> citations;
    private String disclaimer;
    private boolean insufficientEvidence;
}
