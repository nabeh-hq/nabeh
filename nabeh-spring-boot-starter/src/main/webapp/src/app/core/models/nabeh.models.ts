export type BoundaryCode =
  | 'NO_ACTIVE_QUERY'
  | 'INVALID_NUMBER'
  | 'COUNT_TOO_LARGE'
  | 'EXHAUSTED'
  | 'PAGE_OUT_OF_RANGE'
  | 'ALREADY_FIRST_PAGE'
  | 'SHOW_ALL_CEILING'
  | 'CAP_EXCEEDED';

export interface LocaleMetadata {
  tag: string;
  englishName: string;
  nativeName: string;
  direction: 'ltr' | 'rtl';
  formatLocale: string;
}

export interface LocalesResponse {
  defaultLocale: string;
  locales: LocaleMetadata[];
}

export interface ColumnMeta {
  name: string;
  typeName?: string;
  displaySize?: number;
  nullable?: boolean;
}

export interface PageInfo {
  offset: number;
  limit: number;
  page: number;
  hasMore: boolean;
  nextCursor?: string | null;
  prevCursor?: string | null;
  continuation: boolean;
  continuationAction?: string | null;
  rootQuestion?: string | null;
  rootSql?: string | null;
  explicitRowLimit: boolean;
  reportCursor?: string | null;
  capReached: boolean;
  reportRecommended: boolean;
  deterministicSummary?: boolean | null;
  maxOffset?: number | null;
  boundaryCode?: BoundaryCode | null;
}

export interface PageHttpRequest {
  cursor: string;
  pageSize?: number;
  synthesizeAnswer?: boolean;
}

export interface QueryResult {
  sql: string;
  explanation?: string | null;
  answer?: string | null;
  language?: string | null;
  columns: ColumnMeta[];
  rows: Record<string, any>[];
  rowCount: number;
  /** Real total when rows was truncated by the row limit; absent when complete or unknown. */
  totalRowCount?: number | null;
  stageTimings?: Record<string, number>;
  warnings?: string[];
  cached?: boolean;
  pagination?: PageInfo | null;
}

export interface AskRequest {
  question: string;
  fastMode?: boolean;
  useCache?: boolean;
  conversationId?: string;
  dialect?: string;
  synthesizeAnswer?: boolean;
  locale?: string | null;
}

export interface StageEvent {
  stage: string;
  type?: string;
  message?: string;
  detail?: string;
  timestamp?: string;
  payload?: any;
}

export interface SemanticColumn {
  name: string;
  description?: string;
  type?: string;
  pk?: boolean;
  enum?: string[];
  samples?: string[];
  unit?: string;
}

export interface SanitizedTableDto {
  name: string;
  description?: string;
  synonyms?: string[];
  columns: SemanticColumn[];
  joins?: any[];
}

export interface VerifiedQuery {
  question: string;
  sql?: string;
  description?: string;
}

export interface BusinessTerm {
  term: string;
  definition?: string;
}

export interface SanitizedSchemaResponse {
  catalog: string;
  dialect: string;
  tables: SanitizedTableDto[];
  verifiedQueries: VerifiedQuery[];
  businessTerms?: BusinessTerm[];
}

export interface FeedbackRequest {
  question: string;
  sql: string;
  rating: 'POSITIVE' | 'NEGATIVE';
  userComment?: string | null;
  correction?: string | null;
}

export type MessageRole = 'user' | 'assistant' | 'welcome' | 'note';

export interface ChatMessage {
  id: string;
  role: MessageRole;
  text?: string;
  result?: QueryResult;
  error?: {
    code: string;
    message: string;
    details?: Record<string, unknown> | null;
  };
  timestamp: Date;
  questionForFeedback?: string;
  fromHistory?: boolean;
  previewTruncated?: boolean;
  loadingPage?: boolean;
  cursorExpired?: boolean;
  pageError?: string | null;
}

