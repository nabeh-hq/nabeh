import { Injectable, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { TranslocoService } from '@jsverse/transloco';
import { firstValueFrom } from 'rxjs';
import { ApiService } from './api.service';
import { CsrfService } from './csrf.service';
import { LayoutService } from './layout.service';
import { selectPageSummaryKey } from './page-summary';
import { ChatMessage, FeedbackRequest, PageInfo, QueryResult } from '../models/nabeh.models';

export interface PipelineStageInfo {
  stage: string;
  detail: string;
}

export interface ChatSummary {
  conversationId: string;
  title: string;
  pinned: boolean;
  createdAt: string;
  updatedAt: string;
}

@Injectable({
  providedIn: 'root'
})
export class ChatService {
  private readonly api = inject(ApiService);
  private readonly csrfService = inject(CsrfService);
  private readonly http = inject(HttpClient);
  private readonly layout = inject(LayoutService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  readonly messages = signal<ChatMessage[]>([this.createWelcomeMessage()]);
  readonly isStreaming = signal<boolean>(false);
  readonly currentStage = signal<PipelineStageInfo | null>(null);
  readonly stageLog = signal<PipelineStageInfo[]>([]);
  readonly fastMode = signal<boolean>(true);
  readonly useCache = signal<boolean>(true);
  readonly answerSynthesis = signal<boolean>(true);
  readonly conversationId = signal<string>(this.generateConversationId());
  readonly lastSubmittedQuestion = signal<string>('');
  readonly historyEnabled = signal(false);
  readonly memoryEnabled = signal(true);
  readonly chats = signal<ChatSummary[]>([]);
  readonly serverTitle = signal<string | null>(null);
  readonly composerLocked = signal(false);
  readonly olderMessageId = signal<string | null>(null);
  readonly nextCursor = signal<string | null>(null);
  readonly draftQuestion = signal<string>('');
  readonly pendingDraftFocus = signal<number>(0);
  readonly customConversationTitle = computed<string | null>(() => {
    const stored = this.serverTitle()?.trim();
    if (stored) return stored;
    const first = this.messages().find(message => message.role === 'user');
    const text = first?.text?.trim();
    if (!text) return null;
    return text.length > 80 ? text.slice(0, 80) : text;
  });
  readonly conversationTitle = computed(() => {
    const custom = this.customConversationTitle();
    if (custom) return custom;
    // Track active locale so default title updates live when switching languages.
    this.layout.locale();
    return this.t('common.newChat', {}, 'New chat');
  });
  constructor() {
    void this.loadHistoryCapabilities();
  }

  private regenerateTargetId: string | null = null;
  private abortController: AbortController | null = null;

  /** Stops the in-flight stream. A user stop is not shown as an error. */
  stop(): void {
    this.abortController?.abort();
  }

  private t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const translated = this.transloco.translate(key, params);
    return translated && translated !== key ? translated : fallback;
  }

  private async translateInLang(
    lang: string,
    key: string,
    params: Record<string, unknown>,
    fallback: string
  ): Promise<string> {
    if (!this.transloco) return fallback;
    try {
      const value = await firstValueFrom(this.transloco.selectTranslate(key, params, lang));
      return value && value !== key ? value : fallback;
    } catch {
      return fallback;
    }
  }

  private generateConversationId(): string {
    if (typeof crypto !== 'undefined' && crypto.randomUUID) {
      return 'conv-' + crypto.randomUUID();
    }
    return 'conv-' + Date.now().toString(36);
  }

  createWelcomeMessage(): ChatMessage {
    return {
      id: 'welcome-' + Date.now(),
      role: 'welcome',
      timestamp: new Date()
    };
  }

  setFastMode(enabled: boolean): void {
    this.fastMode.set(enabled);
  }

  setUseCache(enabled: boolean): void {
    this.useCache.set(enabled);
  }

  setAnswerSynthesis(enabled: boolean): void {
    this.answerSynthesis.set(enabled);
  }

  /** Prefills the chat composer input and requests focus once mounted. */
  setDraftQuestion(question: string): void {
    this.draftQuestion.set(question);
    this.pendingDraftFocus.update(count => count + 1);
  }

  /** Clears the composer draft and any pending focus request. */
  clearDraftQuestion(): void {
    this.draftQuestion.set('');
    this.pendingDraftFocus.set(0);
  }

  /** Marks the latest composer focus request as handled. */
  consumeDraftFocus(): void {
    this.pendingDraftFocus.set(0);
  }

  async submitQuestion(questionText: string): Promise<void> {
    await this.sendQuestion(questionText, true, this.answerSynthesis());
  }

  /**
   * Starts a fresh conversation thread and immediately submits the given question.
   * Drops prior server memory, assigns a new conversationId, and streams the pipeline.
   */
  async startNewChatWithQuestion(questionText: string): Promise<void> {
    const trimmed = questionText.trim();
    if (!trimmed) return;
    if (this.isStreaming()) {
      this.stop();
    }
    this.startNewChat();
    await this.submitQuestion(trimmed);
  }

  /**
   * Re-issues an earlier question with answer synthesis on, reusing the same
   * conversation id so the server can reuse its cached SQL. No duplicate user
   * message is appended.
   */
  async regenerateAnswer(questionText: string, messageId: string): Promise<void> {
    const trimmed = questionText.trim();
    if (!trimmed || this.isStreaming()) return;
    this.regenerateTargetId = messageId;
    await this.sendQuestion(trimmed, false, true);
  }

  private async sendQuestion(
    questionText: string,
    appendUserMessage: boolean,
    synthesizeAnswer: boolean
  ): Promise<void> {
    const trimmed = questionText.trim();
    if (!trimmed || this.isStreaming()) return;

    this.lastSubmittedQuestion.set(trimmed);

    if (appendUserMessage) {
      const userMsg: ChatMessage = {
        id: 'user-' + Date.now(),
        role: 'user',
        text: trimmed,
        timestamp: new Date()
      };
      this.messages.update(msgs => [...msgs.filter(m => m.role !== 'welcome'), userMsg]);
    }

    this.isStreaming.set(true);
    this.stageLog.set([]);
    this.currentStage.set({ stage: 'STARTING', detail: this.t('chat.connecting', {}, 'Connecting to Nabeh pipeline...') });
    this.abortController?.abort();
    this.abortController = new AbortController();

    try {
      const response = await fetch(this.api.streamUrl, {
        method: 'POST',
        headers: this.csrfService.getHeaders(),
        signal: this.abortController.signal,
        body: JSON.stringify({
          question: trimmed,
          fastMode: this.fastMode(),
          useCache: this.useCache(),
          conversationId: this.conversationId(),
          synthesizeAnswer,
          locale: this.layout.locale()
        })
      });

      // Session expired mid-conversation: Spring Security redirects to the login
      // page, which fetch follows — the "response" is the login HTML page, not SSE.
      if (this.isLoginPage(response)) {
        window.location.href = this.api.loginUrl;
        return;
      }

      if (!response.ok) {
        let errorData: { code: string; message: string; details?: Record<string, unknown> | null };
        try {
          errorData = await response.json();
        } catch {
          errorData = { code: 'HTTP_' + response.status, message: response.statusText };
        }
        this.addErrorMessage(errorData.code, errorData.message, errorData.details ?? null);
        return;
      }

      if (!response.body) {
        this.addErrorMessage('STREAM_ERROR', 'ReadableStream is not supported by the response body.');
        return;
      }

      const reader = response.body.getReader();
      const decoder = new TextDecoder('utf-8');
      let buffer = '';
      let currentEvent = 'message';
      let currentDataLines: string[] = [];
      let receivedResult = false;
      let receivedError = false;

      const dispatchEvent = () => {
        if (currentDataLines.length > 0) {
          const fullData = currentDataLines.join('\n');
          if (currentEvent === 'result') {
            receivedResult = true;
          } else if (currentEvent === 'error') {
            receivedError = true;
          }
          this.handleSseEvent(currentEvent, fullData, trimmed);
          currentDataLines = [];
          currentEvent = 'message';
        }
      };

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;

        buffer += decoder.decode(value, { stream: true });
        const lines = buffer.split('\n');
        buffer = lines.pop() ?? '';

        for (const rawLine of lines) {
          const line = rawLine.replace(/\r$/, '');
          if (line.startsWith('event:')) {
            currentEvent = line.substring(6).trim();
          } else if (line.startsWith('data:')) {
            currentDataLines.push(line.substring(5).trimStart());
          } else if (line === '') {
            dispatchEvent();
          }
        }
      }

      if (buffer.trim()) {
        const remainingLines = buffer.split('\n');
        for (const rawLine of remainingLines) {
          const line = rawLine.replace(/\r$/, '');
          if (line.startsWith('event:')) {
            currentEvent = line.substring(6).trim();
          } else if (line.startsWith('data:')) {
            currentDataLines.push(line.substring(5).trimStart());
          } else if (line === '') {
            dispatchEvent();
          }
        }
      }
      dispatchEvent();
      if (!receivedResult && !receivedError) {
        this.addErrorMessage('NO_RESPONSE', this.t('chat.noResponse', {}, 'The query finished without returning a result or error.'));
      }
    } catch (err: any) {
      if (err?.name === 'AbortError') {
        return;
      }
      console.error('Fetch stream error:', err);
      this.addErrorMessage('STREAM_ERROR', err.message || 'Stream connection failed');
    } finally {
      this.currentStage.set(null);
      this.isStreaming.set(false);
      this.regenerateTargetId = null;
    }
  }

  private handleSseEvent(event: string, dataString: string, question: string): void {
    try {
      const data = JSON.parse(dataString);
      if (event === 'stage' || (data.stage && data.type)) {
        const info: PipelineStageInfo = {
          stage: data.stage || 'STAGE',
          detail: data.message || data.detail || 'Processing request...'
        };
        this.currentStage.set(info);
        this.stageLog.update(log => {
          const last = log[log.length - 1];
          if (last?.stage === info.stage) {
            return [...log.slice(0, -1), info];
          }
          return [...log, info];
        });
      } else if (event === 'result' || (data.sql !== undefined && data.rows !== undefined)) {
        this.currentStage.set(null);
        this.addAssistantResultMessage(data as QueryResult, question);
      } else if (event === 'chat-history') {
        if (data.status === 'failed') {
          console.warn('This turn was not saved to chat history.');
        }
        if (data.status === 'stored') {
          void this.refreshChats();
          void this.refreshTitleLater();
        }
      } else if (event === 'error' || data.code !== undefined) {
        this.currentStage.set(null);
        this.addErrorMessage(
          data.code || 'QUERY_FAILED',
          data.message || 'An error occurred while processing your request.',
          data.details ?? null
        );
      }
    } catch (e) {
      console.error('Failed to parse SSE data:', e, dataString);
    }
  }

  /**
   * True when a fetch() response is really the login page: either it was
   * redirected to /login, or the body is HTML instead of JSON/SSE.
   */
  private isLoginPage(response: Response): boolean {
    if (response.redirected && response.url.includes('/login')) {
      return true;
    }
    const contentType = response.headers.get('content-type') || '';
    return contentType.includes('text/html');
  }

  private addAssistantResultMessage(result: QueryResult, question: string): void {
    const targetId = this.regenerateTargetId;
    if (targetId) {
      this.messages.update(msgs => msgs.map(msg =>
        msg.id === targetId
          ? { ...msg, result, questionForFeedback: question }
          : msg
      ));
      return;
    }
    const assistantMsg: ChatMessage = {
      id: 'assist-' + Date.now(),
      role: 'assistant',
      result,
      questionForFeedback: question,
      timestamp: new Date()
    };
    this.messages.update(msgs => [...msgs, assistantMsg]);
  }

  private addErrorMessage(code: string, message: string, details: Record<string, unknown> | null = null): void {
    const errorMsg: ChatMessage = {
      id: 'error-' + Date.now(),
      role: 'assistant',
      error: { code, message, details },
      timestamp: new Date()
    };
    this.messages.update(msgs => [...msgs, errorMsg]);
  }

  /** Empty the thread and drop server memory, back to the welcome screen. */
  startNewChat(): void {
    if (this.isStreaming()) {
      this.stop();
    }
    this.clearServerMemory();
    this.conversationId.set(this.generateConversationId());
    this.serverTitle.set(null);
    this.composerLocked.set(false);
    this.olderMessageId.set(null);
    this.currentStage.set(null);
    this.stageLog.set([]);
    this.isStreaming.set(false);
    this.lastSubmittedQuestion.set('');
    this.clearDraftQuestion();
    this.messages.set([this.createWelcomeMessage()]);
  }

  /** Drop the prompt cache for this chat and keep the transcript. */
  async clearContext(): Promise<void> {
    if (this.isStreaming() || !this.memoryEnabled()) return;
    const id = this.conversationId();
    if (!id) return;
    if (this.historyEnabled()) {
      const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(id)}/clear-context`, {
        method: 'POST',
        headers: this.csrfService.getHeaders()
      });
      if (!response.ok) return;
    } else {
      this.clearServerMemory();
    }
    this.messages.update(msgs => [...msgs, this.contextNote()]);
  }

  async restoreContext(): Promise<void> {
    if (!this.historyEnabled()) return;
    const ok = await this.continueChat(true);
    if (!ok) return;
    this.messages.update(msgs => msgs.filter(message => message.role !== 'note'));
  }

  async resetConversation(): Promise<void> {
    await this.clearContext();
  }

  private clearServerMemory(): void {
    const oldId = this.conversationId();
    if (!oldId) return;
    this.http.delete(`${this.api.memoryUrl}/${encodeURIComponent(oldId)}`).subscribe({
      error: e => console.error('Failed to clear conversation on server:', e)
    });
  }

  async loadPage(messageId: string, cursor: string, append: boolean): Promise<void> {
    if (!cursor || this.isStreaming()) return;
    const currentMsg = this.messages().find(m => m.id === messageId);
    if (!currentMsg?.result || currentMsg.loadingPage) return;

    this.messages.update(msgs =>
      msgs.map(m => (m.id === messageId ? { ...m, loadingPage: true, cursorExpired: false, pageError: null } : m))
    );

    try {
      const pageResult = await firstValueFrom(this.api.askPage({ cursor, synthesizeAnswer: false }));
      const latestMsg = this.messages().find(m => m.id === messageId);
      let translatedSummary: string | null = null;
      if (latestMsg?.result) {
        const prevRes = latestMsg.result;
        const prevPag = prevRes.pagination ?? null;
        const incomingPag = pageResult.pagination ?? null;
        const prevOffset = prevPag?.offset ?? 0;
        const incomingOffset = incomingPag?.offset ?? 0;
        const contiguousPrefix =
          !append &&
          incomingPag !== null &&
          incomingOffset < prevOffset &&
          incomingOffset + pageResult.rows.length >= prevOffset;
        const prefixCount = contiguousPrefix
          ? Math.max(0, Math.min(pageResult.rows.length, prevOffset - incomingOffset))
          : 0;
        const mergedRowsCount = append
          ? prevRes.rows.length + pageResult.rows.length
          : contiguousPrefix
            ? prefixCount + prevRes.rows.length
            : pageResult.rows.length;
        const mergedOffset = append ? prevOffset : incomingOffset;
        const mergedHasMore = contiguousPrefix
          ? (prevPag?.hasMore ?? incomingPag?.hasMore ?? false)
          : (incomingPag?.hasMore ?? false);
        const mergedCapReached = contiguousPrefix
          ? (prevPag?.capReached ?? false)
          : (incomingPag?.capReached ?? false);
        const mergedReportRecommended = contiguousPrefix
          ? (prevPag?.reportRecommended ?? incomingPag?.reportRecommended ?? false)
          : (incomingPag?.reportRecommended ?? false) || (!!prevPag?.reportRecommended && mergedHasMore);
        const mergedTotalRowCount =
          pageResult.totalRowCount !== undefined ? pageResult.totalRowCount : prevRes.totalRowCount;
        const resolvedMaxOffset =
          incomingPag?.maxOffset ??
          prevPag?.maxOffset ??
          (incomingPag?.capReached ? incomingOffset + pageResult.rows.length : mergedOffset + mergedRowsCount);
        if (prevPag?.continuation && prevPag.deterministicSummary === true && mergedRowsCount > 0) {
          const summaryKey = selectPageSummaryKey(
            mergedOffset,
            mergedRowsCount,
            mergedHasMore,
            mergedCapReached,
            mergedReportRecommended,
            mergedTotalRowCount != null
          );
          const lang = prevRes.language || this.layout.locale();
          const params: Record<string, unknown> = {
            start: mergedOffset + 1,
            end: mergedOffset + mergedRowsCount,
            returnedCount: mergedRowsCount,
            total: mergedTotalRowCount ?? 0,
            maxOffset: resolvedMaxOffset
          };
          translatedSummary = await this.translateInLang(lang, summaryKey, params, prevRes.answer ?? '');
        }
      }
      this.messages.update(msgs =>
        msgs.map(m => {
          if (m.id !== messageId || !m.result) return m;
          const prevRes = m.result;
          const prevPag = prevRes.pagination ?? null;
          const incomingPag = pageResult.pagination ?? null;
          const prevOffset = prevPag?.offset ?? 0;
          const incomingOffset = incomingPag?.offset ?? 0;
          const contiguousPrefix =
            !append &&
            incomingPag !== null &&
            incomingOffset < prevOffset &&
            incomingOffset + pageResult.rows.length >= prevOffset;
          const prefixCount = contiguousPrefix
            ? Math.max(0, Math.min(pageResult.rows.length, prevOffset - incomingOffset))
            : 0;
          const mergedRows = append
            ? [...prevRes.rows, ...pageResult.rows]
            : contiguousPrefix
              ? [...pageResult.rows.slice(0, prefixCount), ...prevRes.rows]
              : pageResult.rows;
          const mergedOffset = append ? prevOffset : incomingOffset;
          const mergedPrevCursor = append ? (prevPag?.prevCursor ?? null) : (incomingPag?.prevCursor ?? null);
          const mergedNextCursor = contiguousPrefix ? (prevPag?.nextCursor ?? null) : (incomingPag?.nextCursor ?? null);
          const mergedHasMore = contiguousPrefix
            ? (prevPag?.hasMore ?? incomingPag?.hasMore ?? false)
            : (incomingPag?.hasMore ?? false);
          const mergedCapReached = contiguousPrefix
            ? (prevPag?.capReached ?? false)
            : (incomingPag?.capReached ?? false);
          const mergedReportRecommended = contiguousPrefix
            ? (prevPag?.reportRecommended ?? incomingPag?.reportRecommended ?? false)
            : (incomingPag?.reportRecommended ?? false) || (!!prevPag?.reportRecommended && mergedHasMore);
          const resolvedMaxOffset =
            incomingPag?.maxOffset ??
            prevPag?.maxOffset ??
            (incomingPag?.capReached ? incomingOffset + pageResult.rows.length : null);
          const mergedPagination: PageInfo | null = incomingPag
            ? {
                ...incomingPag,
                offset: mergedOffset,
                prevCursor: mergedPrevCursor,
                nextCursor: mergedNextCursor,
                hasMore: mergedHasMore,
                capReached: mergedCapReached,
                reportRecommended: mergedReportRecommended,
                deterministicSummary: prevPag?.deterministicSummary ?? incomingPag.deterministicSummary ?? null,
                maxOffset: resolvedMaxOffset,
                boundaryCode: null,
                rootSql: incomingPag.rootSql ?? prevPag?.rootSql ?? null,
                rootQuestion: incomingPag.rootQuestion ?? prevPag?.rootQuestion ?? null
              }
            : null;
          const mergedTotalRowCount =
            pageResult.totalRowCount !== undefined ? pageResult.totalRowCount : prevRes.totalRowCount;
          const mergedAnswer = translatedSummary !== null ? translatedSummary : prevRes.answer;
          const mergedResult: QueryResult = {
            ...prevRes,
            answer: mergedAnswer,
            columns: pageResult.columns.length ? pageResult.columns : prevRes.columns,
            rows: mergedRows,
            rowCount: mergedRows.length,
            totalRowCount: mergedTotalRowCount,
            warnings: pageResult.warnings?.length ? pageResult.warnings : prevRes.warnings,
            pagination: mergedPagination
          };
          return { ...m, result: mergedResult, loadingPage: false, cursorExpired: false, pageError: null };
        })
      );
    } catch (err) {
      const expired = err instanceof HttpErrorResponse && (err.status === 410 || err.status === 400);
      const pageError = expired
        ? null
        : err instanceof HttpErrorResponse && typeof err.error?.message === 'string' && err.error.message.trim()
          ? err.error.message.trim()
          : this.t('common.couldNotLoadRows', {}, 'Could not load more rows. Please try again.');
      this.messages.update(msgs =>
        msgs.map(m => (m.id === messageId ? { ...m, loadingPage: false, cursorExpired: expired, pageError } : m))
      );
    }
  }

  async sendFeedback(
    question: string,
    sql: string,
    rating: 'POSITIVE' | 'NEGATIVE',
    userComment?: string
  ): Promise<boolean> {
    try {
      const payload: FeedbackRequest = {
        question,
        sql,
        rating,
        userComment: userComment?.trim() || null
      };
      const response = await fetch(this.api.feedbackUrl, {
        method: 'POST',
        headers: this.csrfService.getHeaders(),
        body: JSON.stringify(payload)
      });
      if (this.isLoginPage(response)) {
        window.location.href = this.api.loginUrl;
        return false;
      }
      return response.ok;
    } catch (e) {
      console.error('Failed to submit feedback:', e);
      return false;
    }
  }

  async loadHistoryCapabilities(): Promise<void> {
    try {
      const response = await fetch(this.api.chatsUrl + '/capabilities');
      if (!response.ok) {
        this.historyEnabled.set(false);
        return;
      }
      const body = await response.json();
      this.historyEnabled.set(body.enabled === true);
      this.memoryEnabled.set(body.memoryEnabled !== false);
      if (this.historyEnabled()) {
        await this.refreshChats();
      }
    } catch {
      this.historyEnabled.set(false);
    }
  }

  async refreshChats(query = ''): Promise<void> {
    if (!this.historyEnabled()) return;
    const params = new URLSearchParams({ limit: '100' });
    if (query.trim()) params.set('q', query.trim());
    const response = await fetch(`${this.api.chatsUrl}?${params}`);
    if (!response.ok) return;
    const body = await response.json();
    this.chats.set(body.chats ?? []);
    this.nextCursor.set(body.nextCursor || null);
  }

  async loadMoreChats(query = ''): Promise<void> {
    const cursor = this.nextCursor();
    if (!this.historyEnabled() || !cursor) return;
    const params = new URLSearchParams({ limit: '100', cursor });
    if (query.trim()) params.set('q', query.trim());
    const response = await fetch(`${this.api.chatsUrl}?${params}`);
    if (!response.ok) return;
    const body = await response.json();
    const more: ChatSummary[] = body.chats ?? [];
    this.chats.update(current => [...current, ...more]);
    this.nextCursor.set(body.nextCursor || null);
  }

  async openChat(conversationId: string): Promise<void> {
    if (this.isStreaming()) return;
    this.composerLocked.set(true);
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(conversationId)}`);
    if (!response.ok) {
      this.composerLocked.set(false);
      return;
    }
    const body = await response.json();
    this.conversationId.set(conversationId);
    this.serverTitle.set(body.chat?.title ?? null);
    this.olderMessageId.set(body.olderMessageId || null);
    this.messages.set(this.messagesFromTranscript(body));
    const continued = await this.continueChat(false);
    this.composerLocked.set(!continued);
  }

  async deleteChat(conversationId: string): Promise<boolean> {
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(conversationId)}`, {
      method: 'DELETE',
      headers: this.csrfService.getHeaders()
    });
    if (!response.ok) return false;
    if (this.conversationId() === conversationId) {
      this.startNewChat();
    }
    await this.refreshChats();
    return true;
  }

  async renameChat(conversationId: string, title: string): Promise<void> {
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(conversationId)}`, {
      method: 'PATCH',
      headers: this.csrfService.getHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ title })
    });
    if (!response.ok) return;
    if (this.conversationId() === conversationId) this.serverTitle.set(title);
    await this.refreshChats();
  }

  async pinChat(conversationId: string, pinned: boolean): Promise<void> {
    await fetch(`${this.api.chatsUrl}/${encodeURIComponent(conversationId)}`, {
      method: 'PATCH',
      headers: this.csrfService.getHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ pinned })
    });
    await this.refreshChats();
  }

  async retryContinue(): Promise<void> {
    const ok = await this.continueChat(false);
    this.composerLocked.set(!ok);
  }

  async loadOlder(): Promise<void> {
    const before = this.olderMessageId();
    if (!before) return;
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(this.conversationId())}?before=${encodeURIComponent(before)}`);
    if (!response.ok) return;
    const body = await response.json();
    const older = this.messagesFromTranscript(body).filter(message => message.role !== 'note');
    this.olderMessageId.set(body.olderMessageId || null);
    this.messages.update(current => [...older, ...current]);
  }

  private async continueChat(restore: boolean): Promise<boolean> {
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(this.conversationId())}/continue`, {
      method: 'POST',
      headers: this.csrfService.getHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify(restore ? { restore: true } : {})
    });
    return response.ok;
  }

  private async refreshTitleLater(): Promise<void> {
    const id = this.conversationId();
    await new Promise(resolve => setTimeout(resolve, 8500));
    if (this.conversationId() !== id || !this.historyEnabled()) return;
    const response = await fetch(`${this.api.chatsUrl}/${encodeURIComponent(id)}`);
    if (!response.ok) return;
    const body = await response.json();
    if (body.chat?.title) this.serverTitle.set(body.chat.title);
    await this.refreshChats();
  }

  private contextNote(): ChatMessage {
    return {
      id: 'context-' + Date.now(),
      role: 'note',
      text: this.t(
        'chat.contextClearedNote',
        {},
        'Context cleared. Earlier messages stay in this chat and are not sent with new questions.'
      ),
      timestamp: new Date()
    };
  }

  private messagesFromTranscript(body: { chat?: { contextClearedAt?: string | null }; messages?: Array<Record<string, unknown>> }): ChatMessage[] {
    const clearedAt = body.chat?.contextClearedAt ? Date.parse(body.chat.contextClearedAt) : null;
    const mapped: ChatMessage[] = [];
    let dividerAdded = false;
    for (const turn of body.messages ?? []) {
      const created = Date.parse(String(turn['createdAt'] ?? ''));
      if (clearedAt != null && !dividerAdded && created > clearedAt) {
        mapped.push(this.contextNote());
        dividerAdded = true;
      }
      mapped.push({
        id: 'user-' + turn['messageId'],
        role: 'user',
        text: String(turn['question'] ?? ''),
        timestamp: new Date(created)
      });
      if (turn['outcome'] === 'ERROR') {
        mapped.push({
          id: 'err-' + turn['messageId'],
          role: 'assistant',
          error: { code: String(turn['errorCode'] ?? 'ERROR'), message: String(turn['errorMessage'] ?? 'The question failed.') },
          timestamp: new Date(created)
        });
      } else {
        const pagination = (turn['pagination'] as PageInfo | null) ?? null;
        const rawQuestion = String(turn['question'] ?? '');
        const feedbackQuestion = pagination?.rootQuestion || rawQuestion;
        mapped.push({
          id: 'assist-' + turn['messageId'],
          role: 'assistant',
          fromHistory: true,
          previewTruncated: turn['previewTruncated'] === true,
          result: {
            sql: String(turn['sql'] ?? ''),
            explanation: (turn['explanation'] as string | null) ?? null,
            answer: (turn['answer'] as string | null) ?? null,
            language: (turn['language'] as string | null) ?? null,
            columns: (turn['columns'] as QueryResult['columns']) ?? [],
            rows: (turn['rows'] as QueryResult['rows']) ?? [],
            rowCount: Number(turn['rowCount'] ?? 0),
            totalRowCount: turn['totalRowCount'] != null ? Number(turn['totalRowCount']) : null,
            stageTimings: {},
            warnings: [],
            cached: false,
            pagination
          },
          questionForFeedback: feedbackQuestion,
          timestamp: new Date(created)
        });
      }
    }
    if (clearedAt != null && !dividerAdded) mapped.push(this.contextNote());
    return mapped.length ? mapped : [this.createWelcomeMessage()];
  }
}

