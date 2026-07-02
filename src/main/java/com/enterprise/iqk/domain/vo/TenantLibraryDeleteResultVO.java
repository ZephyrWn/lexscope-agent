package com.enterprise.iqk.domain.vo;

import lombok.Builder;
import lombok.Data;

import java.util.Map;

@Data
@Builder
public class TenantLibraryDeleteResultVO {
    private String tenantId;
    private Map<String, Integer> deletedRows;
    private int deletedFiles;
    private int failedFiles;
    private int deletedVectorChunks;
    private String vectorBackupPath;
}
