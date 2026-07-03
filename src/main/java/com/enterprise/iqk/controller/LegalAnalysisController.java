package com.enterprise.iqk.controller;

import com.enterprise.iqk.domain.vo.LegalAnalysisRequestVO;
import com.enterprise.iqk.domain.vo.LegalAnalysisResponseVO;
import com.enterprise.iqk.repository.ChatHistoryRepository;
import com.enterprise.iqk.security.TenantContext;
import com.enterprise.iqk.service.LegalAnalysisService;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@RestController
@RequestMapping("/ai/legal")
@RequiredArgsConstructor
public class LegalAnalysisController {

    private final LegalAnalysisService legalAnalysisService;
    private final ChatHistoryRepository chatHistoryRepository;

    @PostMapping(value = "/analyze", produces = MediaType.APPLICATION_JSON_VALUE)
    public LegalAnalysisResponseVO analyze(@RequestBody LegalAnalysisRequestVO request) {
        validate(request);
        String chatId = sanitize(request.getChatId());
        try {
            LegalAnalysisResponseVO response = legalAnalysisService.analyze(request, currentTenantId());
            chatHistoryRepository.save("legal", chatId);
            return response;
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(BAD_REQUEST, ex.getMessage());
        }
    }

    private void validate(LegalAnalysisRequestVO request) {
        if (request == null || !StringUtils.hasText(request.getChatId())
                || !StringUtils.hasText(request.getQuestion())) {
            throw new ResponseStatusException(BAD_REQUEST, "chatId and question must not be blank");
        }
    }

    private String sanitize(String value) {
        return value == null ? "" : value.replace("'", "").trim();
    }

    private String currentTenantId() {
        return TenantContext.normalize(MDC.get(TenantContext.TENANT_REQUEST_ATTRIBUTE));
    }
}
