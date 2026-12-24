/**
 * Generic API response types.
 * Backend'den gelen tüm yanıtlar bu yapılarla sarmalanır.
 */

/** Single item API response wrapper */
export interface ApiResponse<T> {
  success: boolean;
  data: T;
  message?: string;
  timestamp: string;
}

/** Paginated API response wrapper — backend PagedResponse.java ile birebir uyumlu */
export interface PagedResponse<T> {
  content: T[];
  /** Total matching rows, or null/undefined when the endpoint skipped COUNT(*) (e.g. text search). */
  totalElements?: number | null;
  /** Total pages, or null/undefined when totalElements was not counted. */
  totalPages?: number | null;
  /** Whether at least one more page follows this one. */
  hasNext: boolean;
  page: number;
  size: number;
}

/* ── Pagination Helpers ──────────────────────────────────────── */

/** Backend PagedResponse'dan hesaplanabilir sayfa kontrolleri */
export function hasNextPage(paged: PagedResponse<unknown>): boolean {
  if (typeof paged.hasNext === "boolean") return paged.hasNext;
  return paged.totalPages != null && paged.page + 1 < paged.totalPages;
}

export function hasPreviousPage(paged: PagedResponse<unknown>): boolean {
  return paged.page > 0;
}

/** API error response structure — backend ErrorEnvelope ile uyumlu */
export interface ApiError {
  success: false;
  error: {
    code: string;
    message: string;
    timestamp: string;
    /** Only with SLUG_TAKEN: the next free slug. */
    suggestion?: string;
    /** SOLE_OWNER: workspace names; OWNERSHIP_TRANSFER_REQUIRED: workspace slugs. */
    details?: string[];
    /** Only with OWNERSHIP_TRANSFER_REQUIRED: the workspaces to hand over (slug and name). */
    workspaces?: { slug: string; name: string }[];
  };
}

/** Pagination request parameters */
export interface PaginationParams {
  page?: number;
  size?: number;
  sort?: string;
  direction?: "ASC" | "DESC";
}

/** Date range filter */
export interface DateRange {
  startDate?: string;
  endDate?: string;
}
