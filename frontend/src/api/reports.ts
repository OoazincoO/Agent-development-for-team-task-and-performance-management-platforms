import { request } from './http';
import type { PageResponse, ReportRecord, ReportWritePayload } from './types';

export async function fetchReports(page = 1, size = 50): Promise<PageResponse<ReportRecord>> {
  const data = await request<PageResponse<ReportRecord>>(`/reports?page=${page}&size=${size}`);
  return {
    items: Array.isArray(data?.items) ? data.items : [],
    total: typeof data?.total === 'number' ? data.total : 0,
  };
}

export function saveReportDraft(payload: ReportWritePayload): Promise<ReportRecord> {
  return request<ReportRecord>('/reports', {
    method: 'POST',
    body: payload,
    idempotent: true,
  });
}

export function submitReport(id: string): Promise<ReportRecord> {
  return request<ReportRecord>(`/reports/${encodeURIComponent(id)}/submit`, {
    method: 'POST',
    body: {},
    idempotent: true,
  });
}

export function reviewReport(id: string, comment: string): Promise<ReportRecord> {
  return request<ReportRecord>(`/reports/${encodeURIComponent(id)}/review`, {
    method: 'POST',
    body: { comment },
    idempotent: true,
  });
}

export function returnReport(id: string, reason: string): Promise<ReportRecord> {
  return request<ReportRecord>(`/reports/${encodeURIComponent(id)}/return`, {
    method: 'POST',
    body: { reason },
    idempotent: true,
  });
}
