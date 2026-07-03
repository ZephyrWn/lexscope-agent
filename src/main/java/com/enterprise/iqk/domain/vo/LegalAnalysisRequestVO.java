package com.enterprise.iqk.domain.vo;

import lombok.Data;

@Data
public class LegalAnalysisRequestVO {
    private String chatId;
    private String question;
    private String modelProfile;
}
