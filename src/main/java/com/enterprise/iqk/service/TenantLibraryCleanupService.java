package com.enterprise.iqk.service;

import com.enterprise.iqk.config.properties.IngestionProperties;
import com.enterprise.iqk.config.properties.VectorStoreProperties;
import com.enterprise.iqk.domain.vo.TenantLibraryDeleteResultVO;
import com.enterprise.iqk.security.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class TenantLibraryCleanupService {

    private final JdbcTemplate jdbcTemplate;
    private final IngestionProperties ingestionProperties;
    private final VectorStoreProperties vectorStoreProperties;
    private final VectorStore vectorStore;
    private final ObjectMapper objectMapper;

    @Transactional
    public TenantLibraryDeleteResultVO deleteLibrary(String tenantId) {
        String tenant = TenantContext.normalize(tenantId);
        List<String> taskIds = queryStrings("SELECT task_id FROM agent_task WHERE tenant_id = ?", tenant);
        List<String> memoryIds = queryStrings("SELECT memory_id FROM memory_item WHERE tenant_id = ?", tenant);
        List<String> filePaths = queryStrings("SELECT file_path FROM ingestion_job WHERE tenant_id = ?", tenant);

        Map<String, Integer> deletedRows = new LinkedHashMap<>();
        deleteByValues("agent_event", "task_id", taskIds, deletedRows);
        deleteByValues("agent_step", "task_id", taskIds, deletedRows);
        deletedRows.put("agent_task", deleteByTenant("agent_task", tenant));

        deleteByValues("memory_event", "memory_id", memoryIds, deletedRows);
        deletedRows.put("memory_item", deleteByTenant("memory_item", tenant));

        deletedRows.put("eval_result", deleteByTenant("eval_result", tenant));
        deletedRows.put("eval_run", deleteByTenant("eval_run", tenant));
        deletedRows.put("eval_case", deleteByTenant("eval_case", tenant));
        deletedRows.put("eval_dataset", deleteByTenant("eval_dataset", tenant));

        deletedRows.put("kg_relation", deleteByTenant("kg_relation", tenant));
        deletedRows.put("kg_fact", deleteByTenant("kg_fact", tenant));
        deletedRows.put("kg_entity", deleteByTenant("kg_entity", tenant));

        deletedRows.put("model_ab_exposure", deleteByTenant("model_ab_exposure", tenant));
        deletedRows.put("tenant_usage_daily", deleteByTenant("tenant_usage_daily", tenant));
        deletedRows.put("tenant_budget", deleteByTenant("tenant_budget", tenant));
        deletedRows.put("answer_feedback", deleteByTenant("answer_feedback", tenant));
        deletedRows.put("agent_session_state", deleteByTenant("agent_session_state", tenant));
        deletedRows.put("conversation", deleteByTenant("conversation", tenant));
        deletedRows.put("audit_log", deleteByTenant("audit_log", tenant));
        deletedRows.put("ingestion_job", deleteByTenant("ingestion_job", tenant));

        VectorCleanupResult vectorResult = cleanupVectorStore(tenant);
        FileCleanupResult fileResult = deleteUploadFiles(filePaths);

        return TenantLibraryDeleteResultVO.builder()
                .tenantId(tenant)
                .deletedRows(deletedRows)
                .deletedFiles(fileResult.deleted())
                .failedFiles(fileResult.failed())
                .deletedVectorChunks(vectorResult.deleted())
                .vectorBackupPath(vectorResult.backupPath())
                .build();
    }

    private List<String> queryStrings(String sql, String tenant) {
        return jdbcTemplate.queryForList(sql, String.class, tenant)
                .stream()
                .filter(StringUtils::hasText)
                .toList();
    }

    private int deleteByTenant(String table, String tenant) {
        return jdbcTemplate.update("DELETE FROM " + table + " WHERE tenant_id = ?", tenant);
    }

    private void deleteByValues(String table,
                                String column,
                                List<String> values,
                                Map<String, Integer> deletedRows) {
        if (values == null || values.isEmpty()) {
            deletedRows.put(table, 0);
            return;
        }
        int total = 0;
        for (int start = 0; start < values.size(); start += 200) {
            List<String> batch = values.subList(start, Math.min(start + 200, values.size()));
            String placeholders = String.join(",", batch.stream().map(item -> "?").toList());
            total += jdbcTemplate.update(
                    "DELETE FROM " + table + " WHERE " + column + " IN (" + placeholders + ")",
                    batch.toArray());
        }
        deletedRows.put(table, total);
    }

    private FileCleanupResult deleteUploadFiles(List<String> filePaths) {
        if (filePaths == null || filePaths.isEmpty()) {
            return new FileCleanupResult(0, 0);
        }
        Path uploadRoot = Path.of(ingestionProperties.getStorageDir()).toAbsolutePath().normalize();
        int deleted = 0;
        int failed = 0;
        for (String rawPath : filePaths) {
            if (!StringUtils.hasText(rawPath)) {
                continue;
            }
            try {
                Path path = Path.of(rawPath).toAbsolutePath().normalize();
                if (!path.startsWith(uploadRoot) || !Files.exists(path)) {
                    continue;
                }
                Files.delete(path);
                deleted++;
            } catch (IOException | RuntimeException ex) {
                failed++;
                log.warn("Failed to delete upload file for tenant cleanup: {}", rawPath, ex);
            }
        }
        return new FileCleanupResult(deleted, failed);
    }

    private VectorCleanupResult cleanupVectorStore(String tenant) {
        VectorCleanupResult simpleResult = cleanupSimpleVectorStore(tenant);
        int pgDeleted = cleanupPgVectorStore(tenant);
        return new VectorCleanupResult(
                simpleResult.deleted() + pgDeleted,
                simpleResult.backupPath());
    }

    private VectorCleanupResult cleanupSimpleVectorStore(String tenant) {
        String storePath = vectorStoreProperties.getSimpleStorePath();
        if (!StringUtils.hasText(storePath)) {
            return new VectorCleanupResult(0, "");
        }
        Path path = Path.of(storePath);
        if (!Files.exists(path)) {
            return new VectorCleanupResult(0, "");
        }
        try {
            JsonNode root = objectMapper.readTree(path.toFile());
            if (!(root instanceof ObjectNode objectNode)) {
                return new VectorCleanupResult(0, "");
            }

            List<String> documentIds = new ArrayList<>();
            objectNode.fields().forEachRemaining(entry -> {
                String itemTenant = entry.getValue().path("metadata").path("tenant_id").asText("");
                if (tenant.equals(itemTenant)) {
                    documentIds.add(entry.getKey());
                }
            });
            if (documentIds.isEmpty()) {
                return new VectorCleanupResult(0, "");
            }

            boolean vectorStoreDeleted = invokeVectorStoreDelete(documentIds);
            String backup = backupVectorFile(path);
            objectNode.remove(documentIds);
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), objectNode);
            if (vectorStoreDeleted) {
                persistSimpleVectorStoreIfPossible(path);
            }
            return new VectorCleanupResult(documentIds.size(), backup);
        } catch (IOException | RuntimeException ex) {
            log.warn("Failed to cleanup simple vector store for tenant={}", tenant, ex);
            return new VectorCleanupResult(0, "");
        }
    }

    private String backupVectorFile(Path path) throws IOException {
        String suffix = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(LocalDateTime.now());
        Path backup = path.resolveSibling(path.getFileName() + ".bak-" + suffix);
        Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
        return backup.toString();
    }

    private boolean invokeVectorStoreDelete(List<String> documentIds) {
        try {
            Method method = vectorStore.getClass().getMethod("delete", List.class);
            method.invoke(vectorStore, documentIds);
            return true;
        } catch (Exception ex) {
            log.warn("VectorStore delete(List) is unavailable; simple vector file will still be rewritten.", ex);
            return false;
        }
    }

    private void persistSimpleVectorStoreIfPossible(Path path) {
        if (vectorStore instanceof SimpleVectorStore simpleVectorStore) {
            try {
                simpleVectorStore.save(path.toFile());
            } catch (RuntimeException ex) {
                log.warn("Failed to persist SimpleVectorStore after tenant cleanup", ex);
            }
        }
    }

    private int cleanupPgVectorStore(String tenant) {
        if (!"pgvector".equalsIgnoreCase(vectorStoreProperties.getBackend())) {
            return 0;
        }
        VectorStoreProperties.Pgvector properties = vectorStoreProperties.getPgvector();
        if (!StringUtils.hasText(properties.getUrl())) {
            return 0;
        }
        try {
            DriverManagerDataSource dataSource = new DriverManagerDataSource();
            dataSource.setDriverClassName("org.postgresql.Driver");
            dataSource.setUrl(properties.getUrl());
            dataSource.setUsername(properties.getUsername());
            dataSource.setPassword(properties.getPassword());
            JdbcTemplate pgJdbc = new JdbcTemplate(dataSource);
            return pgJdbc.update(
                    "DELETE FROM " + qualifiedPgTable(properties) + " WHERE metadata->>'tenant_id' = ?",
                    tenant);
        } catch (RuntimeException ex) {
            log.warn("Failed to cleanup pgvector store for tenant={}", tenant, ex);
            return 0;
        }
    }

    private String qualifiedPgTable(VectorStoreProperties.Pgvector properties) {
        String schema = safeIdentifier(properties.getSchema(), "public");
        String table = safeIdentifier(properties.getTable(), "ai_knowledge_chunks");
        return "\"" + schema + "\".\"" + table + "\"";
    }

    private String safeIdentifier(String value, String fallback) {
        String candidate = StringUtils.hasText(value) ? value.trim() : fallback;
        if (!candidate.matches("[A-Za-z0-9_]+")) {
            return fallback;
        }
        return candidate;
    }

    private record FileCleanupResult(int deleted, int failed) {}
    private record VectorCleanupResult(int deleted, String backupPath) {}
}
