package com.enterprise.iqk.controller;

import com.enterprise.iqk.domain.vo.TenantLibraryDeleteRequestVO;
import com.enterprise.iqk.domain.vo.TenantLibraryDeleteResultVO;
import com.enterprise.iqk.security.TenantContext;
import com.enterprise.iqk.service.TenantLibraryCleanupService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/tenant-libraries")
@RequiredArgsConstructor
public class TenantLibraryController {

    private final TenantLibraryCleanupService cleanupService;

    @DeleteMapping("/{tenantId}")
    @PreAuthorize("hasAnyAuthority('ROLE_ADMIN')")
    public TenantLibraryDeleteResultVO deleteLibrary(@PathVariable String tenantId,
                                                     @RequestBody TenantLibraryDeleteRequestVO request) {
        String normalizedTenant = TenantContext.normalize(tenantId);
        String confirmation = request == null ? "" : TenantContext.normalize(request.getConfirmTenantId());
        if (!StringUtils.hasText(request == null ? "" : request.getConfirmTenantId())
                || !normalizedTenant.equals(confirmation)) {
            throw new IllegalArgumentException("资料库确认值不匹配");
        }
        return cleanupService.deleteLibrary(normalizedTenant);
    }
}
