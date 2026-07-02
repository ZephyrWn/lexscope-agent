<template>
  <section class="evaluation-page">
    <aside class="eval-side-panel">
      <div class="eval-panel-head">
        <div>
          <p class="section-label">检查集</p>
          <strong>{{ evalDatasets.length }}</strong>
        </div>
      </div>

      <div class="eval-dataset-list">
        <button
          v-for="dataset in evalDatasets"
          :key="dataset.datasetId"
          type="button"
          :class="{ active: dataset.datasetId === evalSelectedDatasetId }"
          @click="emit('select-dataset', dataset.datasetId)"
        >
          <span>{{ dataset.name }}</span>
          <small>{{ dataset.caseCount }} 条 · {{ shortId(dataset.datasetId) }}</small>
        </button>
        <div v-if="!evalDatasets.length" class="session-empty">暂无检查集</div>
      </div>

      <div class="eval-create-panel">
        <p class="section-label">创建检查集</p>
        <el-input
          :model-value="evalDatasetName"
          size="small"
          placeholder="检查集名称"
          @update:model-value="emit('update:evalDatasetName', String($event))"
        />
        <el-input
          :model-value="evalDatasetDescription"
          size="small"
          placeholder="说明"
          @update:model-value="emit('update:evalDatasetDescription', String($event))"
        />
        <el-input
          :model-value="evalDatasetJson"
          class="eval-json-input"
          type="textarea"
          :rows="11"
          resize="none"
          spellcheck="false"
          @update:model-value="emit('update:evalDatasetJson', String($event))"
        />
        <el-button
          type="primary"
          :loading="evalCreating"
          :disabled="!canUseRemoteSync || !evalDatasetName.trim() || !evalDatasetJson.trim()"
          @click="emit('create-dataset')"
          >创建检查集</el-button
        >
      </div>
    </aside>

    <section class="eval-main-panel">
      <div class="eval-score-strip">
        <div v-for="metric in evalMetricCards" :key="metric.key" class="eval-metric-card">
          <span>{{ metric.label }}</span>
          <strong>{{ metric.current }}</strong>
          <small :class="metric.deltaClass">{{ metric.delta }}</small>
        </div>
      </div>

      <div class="eval-run-grid">
        <div class="eval-run-summary">
          <p class="section-label">参考结果</p>
          <strong>{{ evalBaselineRun?.runId || '暂无' }}</strong>
          <span>{{ formatRunScore(evalBaselineRun?.metrics.runScore) }}</span>
        </div>
        <div class="eval-run-summary current">
          <p class="section-label">当前结果</p>
          <strong>{{ evalCurrentRun?.runId || '暂无' }}</strong>
          <span>{{ formatRunScore(evalCurrentRun?.metrics.runScore) }}</span>
        </div>
      </div>

      <el-table
        :data="evalCurrentRun?.results ?? []"
        class="eval-result-table"
        height="100%"
        empty-text="暂无评测结果"
      >
        <el-table-column prop="caseId" label="问题编号" min-width="120" />
        <el-table-column prop="status" label="状态" width="110" />
        <el-table-column label="得分" width="110">
          <template #default="{ row }">{{ formatPercent(row.score) }}</template>
        </el-table-column>
        <el-table-column label="引用覆盖" width="120">
          <template #default="{ row }">{{ formatPercent(row.citationCoverage) }}</template>
        </el-table-column>
        <el-table-column label="耗时" width="120">
          <template #default="{ row }">{{ row.latencyMs }}ms</template>
        </el-table-column>
        <el-table-column prop="question" label="问题" min-width="280" show-overflow-tooltip />
      </el-table>
    </section>
  </section>
</template>

<script setup lang="ts">
import { ElTable, ElTableColumn } from 'element-plus/es/components/table/index';
import 'element-plus/es/components/table/style/css';
import 'element-plus/es/components/table-column/style/css';
import type { EvalDataset, EvalMetricSummary, EvalRun } from '../types/react';

interface EvalMetricCard {
  key: keyof EvalMetricSummary;
  label: string;
  current: string;
  delta: string;
  deltaClass: string;
}

defineProps<{
  evalDatasets: EvalDataset[];
  evalSelectedDatasetId: string;
  evalDatasetName: string;
  evalDatasetDescription: string;
  evalDatasetJson: string;
  evalCreating: boolean;
  canUseRemoteSync: boolean;
  evalMetricCards: EvalMetricCard[];
  evalBaselineRun: EvalRun | null;
  evalCurrentRun: EvalRun | null;
  shortId: (id: string) => string;
  formatRunScore: (value: number | undefined) => string;
  formatPercent: (value: number | undefined) => string;
}>();

const emit = defineEmits<{
  'update:evalDatasetName': [value: string];
  'update:evalDatasetDescription': [value: string];
  'update:evalDatasetJson': [value: string];
  'select-dataset': [datasetId: string];
  'create-dataset': [];
}>();
</script>

<style scoped>
.evaluation-page {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(260px, 340px) minmax(0, 1fr);
  gap: 14px;
  padding: 14px;
}

.eval-side-panel,
.eval-main-panel {
  min-height: 0;
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  background: var(--ui-card);
}

.eval-side-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 12px;
}

.eval-panel-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.eval-panel-head strong {
  display: block;
  margin-top: 4px;
  font-size: 22px;
}

.eval-dataset-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 260px;
  overflow-y: auto;
}

.eval-dataset-list button {
  width: 100%;
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  padding: 9px 10px;
  text-align: left;
  color: var(--ui-text);
  background: var(--ui-panel);
  cursor: pointer;
}

.eval-dataset-list button.active {
  border-color: var(--ui-accent);
  box-shadow: inset 0 0 0 1px #d0dce9;
}

.eval-dataset-list span,
.eval-dataset-list small {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.eval-dataset-list span {
  font-size: 13px;
  font-weight: 700;
}

.eval-dataset-list small {
  margin-top: 4px;
  color: var(--ui-muted);
}

.eval-create-panel {
  display: grid;
  gap: 8px;
}

.eval-json-input :deep(.el-textarea__inner) {
  font-family: var(--ui-mono);
  font-size: 12px;
  line-height: 1.45;
}

.eval-main-panel {
  display: grid;
  grid-template-rows: auto auto minmax(0, 1fr);
  gap: 12px;
  padding: 12px;
}

.eval-score-strip {
  display: grid;
  grid-template-columns: repeat(6, minmax(112px, 1fr));
  gap: 8px;
}

.eval-metric-card {
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  padding: 10px;
  background: var(--ui-panel);
  min-width: 0;
}

.eval-metric-card span,
.eval-metric-card small {
  display: block;
  font-size: 11px;
  color: var(--ui-muted);
}

.eval-metric-card strong {
  display: block;
  margin: 7px 0 4px;
  font-size: 22px;
  line-height: 1;
}

.eval-metric-card .good {
  color: var(--ui-accent);
}

.eval-metric-card .bad {
  color: #8b4513;
}

.eval-metric-card .neutral {
  color: var(--ui-muted);
}

.eval-run-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.eval-run-summary {
  border: 1px solid var(--ui-border);
  border-radius: 8px;
  padding: 10px;
  background: var(--ui-panel);
}

.eval-run-summary.current {
  border-color: var(--ui-accent);
}

.eval-run-summary strong,
.eval-run-summary span {
  display: block;
  margin-top: 6px;
}

.eval-run-summary strong {
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.eval-run-summary span {
  font-size: 22px;
  font-weight: 800;
}

.eval-result-table {
  min-height: 0;
  border-radius: 10px;
  overflow: hidden;
}

.section-label {
  margin: 0;
  font-size: 12px;
  letter-spacing: 0;
  text-transform: none;
  color: var(--ui-muted);
  font-weight: 650;
}

.session-empty {
  font-size: 12px;
  color: var(--ui-muted);
  padding: 6px;
}

@media (max-width: 1160px) {
  .eval-score-strip {
    grid-template-columns: repeat(3, minmax(112px, 1fr));
  }
}

@media (max-width: 980px) {
  .evaluation-page {
    grid-template-columns: 1fr;
  }

  .eval-dataset-list {
    max-height: 180px;
  }
}

@media (max-width: 680px) {
  .evaluation-page {
    padding: 12px;
  }

  .eval-score-strip,
  .eval-run-grid {
    grid-template-columns: 1fr;
  }
}
</style>
