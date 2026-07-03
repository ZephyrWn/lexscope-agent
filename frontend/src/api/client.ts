import type {
  AuthContext,
  AuthTokenResponse,
  BranchCompareRequest,
  BranchCompareResult,
  BranchMergeRequest,
  BranchMergeResult,
  EvalComparison,
  EvalDataset,
  EvalDatasetCreate,
  EvalRun,
  EvalRunRequest,
  FeedbackRequest,
  IngestionJob,
  ReactChatRequest,
  ReactChatResponse,
  ReactStreamEvent,
  SessionState,
  TenantBudgetUpdate,
  TenantCostSummary,
  TenantLibraryDeleteResult,
} from '../types/react';

const API_BASE = (import.meta.env.VITE_API_BASE as string | undefined) ?? '/api';
const DEFAULT_UPLOAD_API_KEY = 'dev-admin-key-2026';

function resolveApi(path: string): string {
  if (path.startsWith('http://') || path.startsWith('https://')) {
    return path;
  }
  return `${API_BASE}${path}`;
}

function buildAuthHeaders(auth?: AuthContext): HeadersInit {
  const headers: Record<string, string> = {};
  if (auth?.token) {
    headers.Authorization = `Bearer ${auth.token}`;
  } else if (auth?.apiKey) {
    headers['X-API-Key'] = auth.apiKey;
  }
  if (auth?.tenantId) {
    headers['X-Tenant-ID'] = auth.tenantId;
  }
  return headers;
}

async function parseJsonSafely<T>(response: Response): Promise<T | null> {
  const text = await response.text();
  if (!text) {
    return null;
  }
  try {
    return JSON.parse(text) as T;
  } catch {
    return null;
  }
}

function formatHttpError(status: number, message: string): Error {
  return new Error(`HTTP ${status}: ${message || 'request failed'}`);
}

function withQuery(
  path: string,
  params?: Record<string, string | number | boolean | undefined>,
): string {
  if (!params) {
    return path;
  }
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value === undefined || value === null || value === '') {
      return;
    }
    search.set(key, String(value));
  });
  const query = search.toString();
  if (!query) {
    return path;
  }
  return `${path}?${query}`;
}

export async function exchangeApiKey(
  apiKey: string,
  tenantId?: string,
): Promise<AuthTokenResponse> {
  const response = await fetch(resolveApi('/auth/token'), {
    method: 'POST',
    headers: {
      'X-API-Key': apiKey,
      ...(tenantId ? { 'X-Tenant-ID': tenantId } : {}),
    },
  });
  const payload = await parseJsonSafely<AuthTokenResponse>(response);
  if (!response.ok || !payload || payload.ok !== 1) {
    throw formatHttpError(response.status, payload?.msg ?? 'token exchange failed');
  }
  return payload;
}

export async function refreshJwt(refreshToken: string): Promise<AuthTokenResponse> {
  const response = await fetch(resolveApi('/auth/refresh'), {
    method: 'POST',
    headers: {
      'X-Refresh-Token': refreshToken,
    },
  });
  const payload = await parseJsonSafely<AuthTokenResponse>(response);
  if (!response.ok || !payload || payload.ok !== 1) {
    throw formatHttpError(response.status, payload?.msg ?? 'refresh token failed');
  }
  return payload;
}

export async function reactChat(
  request: ReactChatRequest,
  auth?: AuthContext,
  signal?: AbortSignal,
): Promise<ReactChatResponse> {
  const response = await fetch(resolveApi('/ai/react/chat'), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(request),
    signal,
  });
  const payload = await parseJsonSafely<ReactChatResponse>(response);
  if (!response.ok || !payload || payload.ok !== 1) {
    throw formatHttpError(response.status, payload?.msg ?? 'react chat failed');
  }
  return payload;
}

type StreamHandler = (event: ReactStreamEvent, payload: unknown) => void;

interface ParsedEvent {
  event: ReactStreamEvent;
  payload: unknown;
}

const STREAM_EVENTS = new Set<ReactStreamEvent>(['trace', 'token', 'done', 'error']);

function toStreamEvent(value: string): ReactStreamEvent | null {
  const normalized = value.trim();
  return STREAM_EVENTS.has(normalized as ReactStreamEvent)
    ? (normalized as ReactStreamEvent)
    : null;
}

function parseSseChunk(rawChunk: string): ParsedEvent | null {
  const normalized = rawChunk.replace(/\r/g, '');
  const lines = normalized.split('\n');
  let eventName: ReactStreamEvent = 'token';
  const dataLines: string[] = [];
  for (const line of lines) {
    const trimmedLine = line.trimStart();
    if (!trimmedLine.trim()) {
      continue;
    }
    if (trimmedLine.startsWith('data:event:')) {
      const parsed = toStreamEvent(trimmedLine.slice('data:event:'.length));
      if (parsed) {
        eventName = parsed;
      }
      continue;
    }
    if (trimmedLine.startsWith('data:data:')) {
      const payload = trimmedLine.slice('data:data:'.length).trim();
      if (payload) {
        dataLines.push(payload);
      }
      continue;
    }
    if (trimmedLine.startsWith('event:')) {
      const parsed = toStreamEvent(trimmedLine.slice('event:'.length));
      if (parsed) {
        eventName = parsed;
      }
      continue;
    }
    if (trimmedLine.startsWith('data:')) {
      const payload = trimmedLine.slice('data:'.length).trim();
      const embeddedEvent = toStreamEvent(payload);
      if (embeddedEvent && dataLines.length === 0) {
        eventName = embeddedEvent;
        continue;
      }
      if (payload || dataLines.length > 0) {
        dataLines.push(payload);
      }
    }
  }
  if (dataLines.length === 0) {
    return null;
  }
  const joined = dataLines.join('\n');
  try {
    return {
      event: eventName,
      payload: JSON.parse(joined),
    };
  } catch {
    return {
      event: eventName,
      payload: joined,
    };
  }
}

function takeNextChunk(input: string): { chunk: string; rest: string } | null {
  const lf = input.indexOf('\n\n');
  const crlf = input.indexOf('\r\n\r\n');

  if (lf < 0 && crlf < 0) {
    return null;
  }

  let splitAt = lf;
  let separatorLength = 2;
  if (lf < 0 || (crlf >= 0 && crlf < lf)) {
    splitAt = crlf;
    separatorLength = 4;
  }

  return {
    chunk: input.slice(0, splitAt),
    rest: input.slice(splitAt + separatorLength),
  };
}

function streamInitErrorMessage(payload: unknown): string {
  if (payload && typeof payload === 'object') {
    const record = payload as Record<string, unknown>;
    const msg = record.msg ?? record.message ?? record.error ?? record.detail;
    if (typeof msg === 'string' && msg.trim()) {
      return msg.trim();
    }
  }
  if (typeof payload === 'string' && payload.trim()) {
    return payload.trim();
  }
  return 'stream init failed';
}

export async function streamReactChat(
  request: ReactChatRequest,
  auth: AuthContext | undefined,
  onEvent: StreamHandler,
  signal?: AbortSignal,
): Promise<void> {
  const response = await fetch(resolveApi('/ai/react/chat/stream'), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(request),
    signal,
  });

  if (!response.ok) {
    const errPayload = await parseJsonSafely<unknown>(response);
    throw formatHttpError(response.status, streamInitErrorMessage(errPayload));
  }
  if (!response.body) {
    throw new Error('SSE stream body is empty');
  }

  const reader = response.body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let reading = true;

  while (reading) {
    const { done, value } = await reader.read();
    if (done) {
      reading = false;
      continue;
    }
    buffer += decoder.decode(value, { stream: true });

    let next = takeNextChunk(buffer);
    while (next) {
      const chunk = next.chunk;
      buffer = next.rest;
      const parsed = parseSseChunk(chunk);
      if (parsed) {
        onEvent(parsed.event, parsed.payload);
      }
      next = takeNextChunk(buffer);
    }
  }

  buffer += decoder.decode();

  if (buffer.trim()) {
    const parsed = parseSseChunk(buffer);
    if (parsed) {
      onEvent(parsed.event, parsed.payload);
    }
  }
}

export async function uploadLegalFile(
  chatId: string,
  file: File,
  auth?: AuthContext,
): Promise<{ ok: number; msg: string; job?: IngestionJob }> {
  const form = new FormData();
  form.append('file', file);
  const uploadAuth: AuthContext = {
    apiKey: DEFAULT_UPLOAD_API_KEY,
    tenantId: auth?.tenantId || 'public',
  };
  const response = await fetch(resolveApi(`/ai/pdf/upload/${encodeURIComponent(chatId)}`), {
    method: 'POST',
    headers: {
      ...buildAuthHeaders(uploadAuth),
      'X-Idempotency-Key': `frontend-${chatId}-${file.size}-${file.lastModified}`,
    },
    body: form,
  });
  const payload = await parseJsonSafely<{
    ok: number;
    msg: string;
    job?: IngestionJob;
  }>(response);
  if (!response.ok || !payload || payload.ok !== 1) {
    throw formatHttpError(response.status, payload?.msg ?? 'upload failed');
  }
  return payload;
}

export async function listIngestionJobs(
  chatId: string,
  auth?: AuthContext,
): Promise<IngestionJob[]> {
  const response = await fetch(
    resolveApi(withQuery('/ingestion/jobs', { chatId, limit: 5 })),
    {
      method: 'GET',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<IngestionJob[]>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'ingestion status failed');
  }
  return payload;
}

export async function deleteTenantLibrary(
  tenantId: string,
  confirmTenantId: string,
  auth?: AuthContext,
): Promise<TenantLibraryDeleteResult> {
  const response = await fetch(resolveApi(`/tenant-libraries/${encodeURIComponent(tenantId)}`), {
    method: 'DELETE',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify({ confirmTenantId }),
  });
  const payload = await parseJsonSafely<TenantLibraryDeleteResult>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'delete library failed');
  }
  return payload;
}

export async function fetchPdfFile(chatId: string, auth?: AuthContext): Promise<Blob> {
  const response = await fetch(resolveApi(`/ai/pdf/file/${encodeURIComponent(chatId)}`), {
    method: 'GET',
    headers: buildAuthHeaders(auth),
  });
  if (!response.ok) {
    const payload = await parseJsonSafely<{ msg?: string; message?: string; error?: string }>(response);
    throw formatHttpError(
      response.status,
      payload?.msg ?? payload?.message ?? payload?.error ?? 'pdf preview failed',
    );
  }
  const blob = await response.blob();
  return blob.type === 'application/pdf' ? blob : new Blob([blob], { type: 'application/pdf' });
}

interface PagedResult<T> {
  items: T[];
  total: number;
  page: number;
  pageSize: number;
}

export async function listSessionStates(
  auth?: AuthContext,
  params?: {
    page?: number;
    pageSize?: number;
    search?: string;
    workspace?: string;
    includeArchived?: boolean;
  },
): Promise<PagedResult<SessionState>> {
  const response = await fetch(
    resolveApi(
      withQuery('/ai/sessions', {
        page: params?.page ?? 1,
        pageSize: params?.pageSize ?? 50,
        search: params?.search ?? '',
        workspace: params?.workspace ?? 'all',
        includeArchived: params?.includeArchived ?? true,
      }),
    ),
    {
      method: 'GET',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<PagedResult<SessionState>>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'list sessions failed');
  }
  return payload;
}

export async function saveSessionState(
  session: SessionState,
  auth?: AuthContext,
): Promise<SessionState> {
  const response = await fetch(resolveApi(`/ai/sessions/${encodeURIComponent(session.id)}`), {
    method: 'PUT',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(session),
  });
  const payload = await parseJsonSafely<SessionState>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'save session failed');
  }
  return payload;
}

export async function deleteSessionState(sessionId: string, auth?: AuthContext): Promise<void> {
  const response = await fetch(resolveApi(`/ai/sessions/${encodeURIComponent(sessionId)}`), {
    method: 'DELETE',
    headers: buildAuthHeaders(auth),
  });
  if (!response.ok) {
    const payload = await parseJsonSafely<Record<string, unknown>>(response);
    const message =
      typeof payload?.msg === 'string'
        ? payload.msg
        : typeof payload?.message === 'string'
          ? payload.message
          : 'delete session failed';
    throw formatHttpError(response.status, message);
  }
}

export async function setSessionPinned(
  sessionId: string,
  value: boolean,
  auth?: AuthContext,
): Promise<SessionState> {
  const response = await fetch(
    resolveApi(withQuery(`/ai/sessions/${encodeURIComponent(sessionId)}/pin`, { value })),
    {
      method: 'POST',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<SessionState>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'set session pin failed');
  }
  return payload;
}

export async function setSessionArchived(
  sessionId: string,
  value: boolean,
  auth?: AuthContext,
): Promise<SessionState> {
  const response = await fetch(
    resolveApi(withQuery(`/ai/sessions/${encodeURIComponent(sessionId)}/archive`, { value })),
    {
      method: 'POST',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<SessionState>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'set session archive failed');
  }
  return payload;
}

export async function compareSessionBranches(
  sessionId: string,
  request: BranchCompareRequest,
  auth?: AuthContext,
): Promise<BranchCompareResult> {
  const response = await fetch(
    resolveApi(`/ai/sessions/${encodeURIComponent(sessionId)}/branches/compare`),
    {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...buildAuthHeaders(auth),
      },
      body: JSON.stringify(request),
    },
  );
  const payload = await parseJsonSafely<BranchCompareResult>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'compare branches failed');
  }
  return payload;
}

export async function mergeSessionBranches(
  sessionId: string,
  request: BranchMergeRequest,
  auth?: AuthContext,
): Promise<BranchMergeResult> {
  const response = await fetch(
    resolveApi(`/ai/sessions/${encodeURIComponent(sessionId)}/branches/merge`),
    {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...buildAuthHeaders(auth),
      },
      body: JSON.stringify(request),
    },
  );
  const payload = await parseJsonSafely<BranchMergeResult>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'merge branches failed');
  }
  return payload;
}

interface BasicResult {
  ok: number;
  msg: string;
}

export async function submitAnswerFeedback(
  request: FeedbackRequest,
  auth?: AuthContext,
): Promise<void> {
  const response = await fetch(resolveApi('/ai/feedback'), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(request),
  });
  const payload = await parseJsonSafely<BasicResult>(response);
  if (!response.ok || !payload || payload.ok !== 1) {
    throw formatHttpError(response.status, payload?.msg ?? 'submit feedback failed');
  }
}

export async function getTenantCostSummary(auth?: AuthContext): Promise<TenantCostSummary> {
  const response = await fetch(resolveApi('/cost/summary'), {
    method: 'GET',
    headers: buildAuthHeaders(auth),
  });
  const payload = await parseJsonSafely<TenantCostSummary>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'cost summary failed');
  }
  return payload;
}

export async function updateTenantBudget(
  request: TenantBudgetUpdate,
  auth?: AuthContext,
): Promise<TenantCostSummary> {
  const response = await fetch(resolveApi('/cost/budget'), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(request),
  });
  const payload = await parseJsonSafely<TenantCostSummary>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'update budget failed');
  }
  return payload;
}

export async function createEvalDataset(
  request: EvalDatasetCreate,
  auth?: AuthContext,
): Promise<EvalDataset> {
  const response = await fetch(resolveApi('/ai/evaluation/datasets'), {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...buildAuthHeaders(auth),
    },
    body: JSON.stringify(request),
  });
  const payload = await parseJsonSafely<EvalDataset>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'create evaluation dataset failed');
  }
  return payload;
}

export async function listEvalDatasets(auth?: AuthContext): Promise<EvalDataset[]> {
  const response = await fetch(resolveApi('/ai/evaluation/datasets'), {
    method: 'GET',
    headers: buildAuthHeaders(auth),
  });
  const payload = await parseJsonSafely<EvalDataset[]>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'list evaluation datasets failed');
  }
  return payload;
}

export async function triggerEvalRun(
  datasetId: string,
  request: EvalRunRequest,
  auth?: AuthContext,
): Promise<EvalRun> {
  const response = await fetch(
    resolveApi(`/ai/evaluation/datasets/${encodeURIComponent(datasetId)}/runs`),
    {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...buildAuthHeaders(auth),
      },
      body: JSON.stringify(request),
    },
  );
  const payload = await parseJsonSafely<EvalRun>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'trigger evaluation run failed');
  }
  return payload;
}

export async function getEvalComparison(
  datasetId: string,
  auth?: AuthContext,
): Promise<EvalComparison> {
  const response = await fetch(
    resolveApi(`/ai/evaluation/datasets/${encodeURIComponent(datasetId)}/comparison`),
    {
      method: 'GET',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<EvalComparison>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'load evaluation comparison failed');
  }
  return payload;
}

export async function markEvalRunBaseline(runId: string, auth?: AuthContext): Promise<EvalRun> {
  const response = await fetch(
    resolveApi(`/ai/evaluation/runs/${encodeURIComponent(runId)}/baseline`),
    {
      method: 'POST',
      headers: buildAuthHeaders(auth),
    },
  );
  const payload = await parseJsonSafely<EvalRun>(response);
  if (!response.ok || !payload) {
    throw formatHttpError(response.status, 'mark evaluation baseline failed');
  }
  return payload;
}

export async function exportEvalRunReport(runId: string, auth?: AuthContext): Promise<string> {
  const response = await fetch(
    resolveApi(`/ai/evaluation/runs/${encodeURIComponent(runId)}/report`),
    {
      method: 'GET',
      headers: buildAuthHeaders(auth),
    },
  );
  const text = await response.text();
  if (!response.ok) {
    throw formatHttpError(response.status, text || 'export evaluation report failed');
  }
  return text;
}
