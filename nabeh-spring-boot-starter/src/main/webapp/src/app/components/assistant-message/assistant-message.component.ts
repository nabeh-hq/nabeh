import { Component, Input, ViewChild, computed, effect, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { asapScheduler, observeOn, skip } from 'rxjs';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { MenuModule } from 'primeng/menu';
import { TextareaModule } from 'primeng/textarea';
import { MenuItem } from 'primeng/api';
import { SqlCardComponent } from '../sql-card/sql-card.component';
import { DataTableComponent } from '../data-table/data-table.component';
import { ScheduleDialogComponent } from '../schedule-dialog/schedule-dialog.component';
import { ChatMessage, QueryResult } from '../../core/models/nabeh.models';
import { ReportFormat } from '../../core/models/report.models';
import { SavedQuery } from '../../core/models/saved-query.models';
import { ChatService } from '../../core/services/chat.service';
import { LayoutService } from '../../core/services/layout.service';
import { SchemaService } from '../../core/services/schema.service';
import { ReportService } from '../../core/services/report.service';
import { SavedQueryService } from '../../core/services/saved-query.service';
import { CsvExportService } from '../../core/services/csv-export.service';
import { ArabicDirective, isArabic } from '../../shared/directives/arabic.directive';
import { IconComponent } from '../icon/icon.component';
import { ResultChartComponent } from '../result-chart/result-chart.component';
import { ChartExportHandle, ChartSpec, ChartType } from '../../core/charts/chart.models';
import { inferChartSpec } from '../../core/charts/chart-inferrer';

type ResultTab = 'chart' | 'table' | 'sql' | 'trace';
export interface FollowUpChipItem {
  action: 'NEXT_PAGE' | 'EXPORT_REPORT';
  label: string;
}

const STAGE_ORDER = ['INTERPRET', 'PLAN', 'GENERATE', 'VALIDATE', 'EXPLAIN', 'EXECUTE', 'ANSWER'];

@Component({
  selector: 'nabeh-assistant-message',
  standalone: true,
  imports: [
    CommonModule,
    FormsModule,
    ButtonModule,
    MenuModule,
    TextareaModule,
    TranslocoPipe,
    SqlCardComponent,
    DataTableComponent,
    ScheduleDialogComponent,
    ArabicDirective,
    IconComponent,
    ResultChartComponent
  ],
  templateUrl: './assistant-message.component.html',
  styleUrls: ['./assistant-message.component.scss']
})
export class AssistantMessageComponent {
  readonly reportService = inject(ReportService);
  readonly chatService = inject(ChatService);
  readonly layout = inject(LayoutService);
  readonly savedQueryService = inject(SavedQueryService);
  readonly schemaService = inject(SchemaService);
  private readonly csvExport = inject(CsvExportService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  private readonly _message = signal<ChatMessage | undefined>(undefined);
  private readonly _isLatest = signal(false);

  private activeMessageId: string | null = null;
  private userPickedTab = false;

  @Input({ required: true })
  set message(value: ChatMessage) {
    if (value && value.id !== this.activeMessageId) {
      this.activeMessageId = value.id;
      this.userPickedTab = false;
      this.chartTypeOverride.set(null);
      this.chartMeasureOverride.set(null);
      this.chartDimensionOverride.set(null);
    }
    this._message.set(value);
  }
  get message(): ChatMessage {
    return this._message()!;
  }

  @Input()
  set isLatest(value: boolean) {
    this._isLatest.set(!!value);
  }
  get isLatest(): boolean {
    return this._isLatest();
  }
  @ViewChild(SqlCardComponent) sqlCard?: SqlCardComponent;
  @ViewChild('dataTable') dataTable?: DataTableComponent;
  @ViewChild('resultChart') resultChart?: ChartExportHandle;

  readonly tab = signal<ResultTab>('table');
  readonly chartTypeOverride = signal<ChartType | null>(null);
  readonly chartMeasureOverride = signal<string | null>(null);
  readonly chartDimensionOverride = signal<string | null>(null);
  readonly expanded = signal(false);
  readonly fixOpen = signal(false);
  readonly scheduleVisible = signal(false);
  readonly tableFilter = signal('');
  readonly searchOpen = signal(false);
  private readonly translationTick = signal(0);
  scheduleTarget: SavedQuery | null = null;
  scheduleDefaultName: string | null = null;
  fixNote = '';
  private scheduleAfterSave = false;

  readonly chartSpec = computed<ChartSpec | null>(() => {
    const msg = this._message();
    const res = msg?.result;
    if (!res || (!!res.pagination?.continuation && res.columns.length === 0 && res.rows.length === 0)) {
      return null;
    }
    return inferChartSpec(res, this.schemaService.schema(), {
      fromHistory: !!msg.fromHistory,
      previewTruncated: !!msg.previewTruncated,
      pinnedDimension: this.chartDimensionOverride(),
      pinnedMeasure: this.chartMeasureOverride()
    });
  });

  constructor() {
    this.transloco?.langChanges$
      .pipe(skip(1), observeOn(asapScheduler), takeUntilDestroyed())
      .subscribe(() => this.translationTick.update(v => v + 1));
    this.transloco?.events$
      .pipe(observeOn(asapScheduler), takeUntilDestroyed())
      .subscribe(event => {
        if (event.type === 'translationLoadSuccess') {
          this.translationTick.update(v => v + 1);
        }
      });

    effect(() => {
      const spec = this.chartSpec();
      if (!this.userPickedTab) {
        const target: ResultTab = spec?.autoActivate ? 'chart' : 'table';
        if (this.tab() !== target) {
          this.tab.set(target);
        }
      } else if (this.tab() === 'chart' && !spec) {
        this.tab.set('table');
      }
    });
  }

  selectTab(next: ResultTab): void {
    this.userPickedTab = true;
    this.tab.set(next);
  }

  onChartDimensionChange(dim: string | null): void {
    this.chartTypeOverride.set(null);
    this.chartDimensionOverride.set(dim);
  }

  toggleSearch(): void {
    const next = !this.searchOpen();
    this.searchOpen.set(next);
    if (!next) {
      this.tableFilter.set('');
    }
  }

  closeSearch(): void {
    this.searchOpen.set(false);
    this.tableFilter.set('');
  }

  get isAnswerArabic(): boolean {
    return isArabic(this.message.result?.answer);
  }

  get stageTimingEntries(): [string, number][] {
    if (!this.message.result?.stageTimings) return [];
    return Object.entries(this.message.result.stageTimings);
  }

  get traceStages(): { key: string; label: string; time: string; cached: boolean }[] {
    const timings = this.message.result?.stageTimings || {};
    const known = new Map(Object.entries(timings).map(([key, value]) => [key.toUpperCase(), value]));
    const keys = [...STAGE_ORDER];
    for (const key of known.keys()) {
      if (!keys.includes(key)) keys.push(key);
    }
    return keys.map(key => {
      const value = known.get(key);
      const cached = key === 'GENERATE' && !!this.message.result?.cached;
      return {
        key,
        label: key.charAt(0) + key.slice(1).toLowerCase(),
        time: value === undefined || cached ? '—' : `${value} ms`,
        cached
      };
    });
  }

  get totalMs(): number {
    return this.stageTimingEntries.reduce((sum, entry) => sum + (Number(entry[1]) || 0), 0);
  }

  get shownRows(): number {
    return this.message.result?.rows?.length ?? 0;
  }

  get effectiveSql(): string {
    return this.message.result?.pagination?.rootSql || this.message.result?.sql || '';
  }

  get effectiveQuestion(): string | undefined {
    return this.message.result?.pagination?.rootQuestion || this.message.questionForFeedback;
  }

  get isStoredPreviewTruncated(): boolean {
    const res = this.message.result;
    return !!this.message.fromHistory && !!res && (!!this.message.previewTruncated || (res.rowCount > 0 && this.shownRows < res.rowCount));
  }

  get canPaginate(): boolean {
    const p = this.message.result?.pagination;
    return !this.message.fromHistory && !this.message.cursorExpired && !!p;
  }

  get isBoundaryNotice(): boolean {
    const res = this.message.result;
    return !!res?.pagination?.continuation && res.columns.length === 0 && res.rows.length === 0;
  }

  readonly followUpChipItems = computed<FollowUpChipItem[]>(() => {
    const msg = this._message();
    const res = msg?.result;
    const p = res?.pagination;
    if (
      !this._isLatest() ||
      !msg ||
      !res ||
      msg.cursorExpired ||
      !p ||
      this.chatService.isStreaming() ||
      this.chatService.composerLocked()
    ) {
      return [];
    }
    const ar = this.isTurnArabic(msg, res);
    const turnLang = res.language || (ar ? 'ar' : 'en');
    const nextLabel = this.tLang(turnLang, 'common.nextPage', {}, ar ? 'التالي' : 'Next page');
    const exportLabel = this.tLang(turnLang, 'common.exportFullReport', {}, ar ? 'تصدير التقرير الكامل' : 'Export full report');
    const exportAllowed =
      this.reportService.visible() && (!!(p.rootQuestion || msg.questionForFeedback) || !!p.reportCursor);
    const boundaryNotice = !!p.continuation && res.columns.length === 0 && res.rows.length === 0;
    const chips: FollowUpChipItem[] = [];

    if (boundaryNotice) {
      const recoverableAction =
        p.continuationAction === 'PREV_PAGE' ||
        p.continuationAction === 'GOTO_PAGE' ||
        p.continuationAction === 'SHOW_ALL';
      const invalidPageNotice = p.boundaryCode === 'INVALID_NUMBER';
      if (recoverableAction && !!p.rootSql && !p.capReached && !invalidPageNotice) {
        const prior = this.findNearestPriorDataTurn(msg.id);
        const priorPag = prior?.result?.pagination;
        if (prior && !prior.cursorExpired && priorPag?.hasMore && !priorPag.capReached) {
          chips.push({ action: 'NEXT_PAGE', label: nextLabel });
        }
      }
      if ((p.capReached || p.reportRecommended) && exportAllowed) {
        chips.push({ action: 'EXPORT_REPORT', label: exportLabel });
      }
      return chips;
    }

    if (p.hasMore && !p.capReached) {
      chips.push({ action: 'NEXT_PAGE', label: nextLabel });
    }
    if ((p.capReached || p.reportRecommended) && exportAllowed) {
      chips.push({ action: 'EXPORT_REPORT', label: exportLabel });
    }
    return chips;
  });

  readonly followUpChipsSignal = computed<string[]>(() =>
    this.followUpChipItems().map(item => item.label)
  );

  private findNearestPriorDataTurn(messageId: string): ChatMessage | null {
    const messages = this.chatService.messages();
    const idx = messages.findIndex(m => m.id === messageId);
    const startIdx = idx >= 0 ? idx - 1 : messages.length - 1;
    for (let i = startIdx; i >= 0; i--) {
      const candidate = messages[i];
      if (candidate.role === 'note') {
        break;
      }
      const res = candidate.result;
      if (candidate.role !== 'assistant' || !res) {
        continue;
      }
      const isCandidateBoundary = !!res.pagination?.continuation && res.columns.length === 0 && res.rows.length === 0;
      if (isCandidateBoundary) {
        continue;
      }
      return candidate;
    }
    return null;
  }

  private isTurnArabic(msg: ChatMessage, res: QueryResult): boolean {
    if (res.answer && res.answer.trim().length > 0) {
      return isArabic(res.answer);
    }
    if (res.language) {
      return res.language.toLowerCase() === 'ar';
    }
    return isArabic(res.pagination?.rootQuestion || msg.questionForFeedback);
  }

  private pluralizeRow(count: number): string {
    return count === 1 ? 'row' : 'rows';
  }

  get followUpChips(): string[] {
    return this.followUpChipsSignal();
  }

  get rowRangeLabel(): string {
    const res = this.message.result;
    if (!res) return '0 rows';
    const offset = res.pagination?.offset ?? 0;
    const displayCount = this.isStoredPreviewTruncated ? this.shownRows : res.rowCount;
    const total = res.totalRowCount;
    if (displayCount <= 0) {
      return '0 rows';
    }
    if (offset > 0) {
      const start = offset + 1;
      const end = offset + displayCount;
      const denom = total != null && total >= end ? total : null;
      return denom != null
        ? `${start}–${end} of ${denom} ${this.pluralizeRow(denom)}`
        : `${start}–${end} ${this.pluralizeRow(displayCount)}`;
    }
    if (total != null && total > displayCount) {
      return `${displayCount} of ${total} ${this.pluralizeRow(total)}`;
    }
    if (total == null && res.rowCount > displayCount) {
      return res.pagination?.hasMore
        ? `${displayCount} of ${res.rowCount} loaded ${this.pluralizeRow(res.rowCount)}`
        : `${displayCount} of ${res.rowCount} ${this.pluralizeRow(res.rowCount)}`;
    }
    return `${displayCount} ${this.pluralizeRow(displayCount)}`;
  }

  get resultFootLeadCount(): string {
    const res = this.message.result;
    const offset = res?.pagination?.offset ?? 0;
    if (offset > 0 && !this.tableFilter() && this.shownRows > 0) {
      return `${offset + 1}–${offset + this.shownRows}`;
    }
    return String(this.dataTable ? this.dataTable.filteredRowCount : this.shownRows);
  }

  get resultFootRangeLabel(): string {
    const res = this.message.result;
    if (!res) return '';
    const offset = res.pagination?.offset ?? 0;
    const total = res.totalRowCount;
    if (this.tableFilter()) {
      if (this.isStoredPreviewTruncated) {
        return `of ${this.shownRows} preview ${this.pluralizeRow(this.shownRows)}`;
      }
      const partialSlice = offset > 0 || (total != null && total > this.shownRows) || !!res.pagination?.hasMore;
      if (partialSlice) {
        return `of ${this.shownRows} loaded ${this.pluralizeRow(this.shownRows)}`;
      }
      return `of ${this.shownRows} ${this.pluralizeRow(this.shownRows)}`;
    }
    if (offset > 0) {
      const end = offset + this.shownRows;
      const denom = total != null && total >= end ? total : null;
      return denom != null ? `of ${denom} ${this.pluralizeRow(denom)}` : this.pluralizeRow(this.shownRows);
    }
    if (total != null) {
      const denom = Math.max(total, res.rowCount, this.shownRows);
      return `of ${denom} ${this.pluralizeRow(denom)}`;
    }
    if (res.pagination?.hasMore) {
      return res.rowCount > this.shownRows
        ? `of ${res.rowCount} loaded ${this.pluralizeRow(res.rowCount)}`
        : this.pluralizeRow(this.shownRows);
    }
    const denom = Math.max(res.rowCount, this.shownRows);
    return `of ${denom} ${this.pluralizeRow(denom)}`;
  }

  get followUpArabic(): boolean {
    const res = this.message.result;
    if (!res) {
      return isArabic(this.effectiveQuestion);
    }
    return this.isTurnArabic(this.message, res);
  }

  get canExport(): boolean {
    return this.reportService.visible() && (!!this.effectiveQuestion || !!this.message.result?.pagination?.reportCursor);
  }

  get canShowExportMenu(): boolean {
    return this.canExport || (this.message.result?.rows?.length ?? 0) > 0;
  }

  loadNextPage(): void {
    const nextCursor = this.message.result?.pagination?.nextCursor;
    if (nextCursor) {
      void this.chatService.loadPage(this.message.id, nextCursor, true);
    }
  }

  loadPreviousPage(): void {
    const prevCursor = this.message.result?.pagination?.prevCursor;
    if (prevCursor) {
      void this.chatService.loadPage(this.message.id, prevCursor, false);
    }
  }

  rerunRootQuery(): void {
    const question = this.effectiveQuestion;
    if (question) {
      this.chatService.submitQuestion(question);
    }
  }

  sendFollowUpChip(chip: string | FollowUpChipItem): void {
    const item = typeof chip === 'string'
      ? this.followUpChipItems().find(c => c.label === chip) ?? null
      : chip;
    if (item?.action === 'EXPORT_REPORT') {
      this.exportReport(this.preferredFormat());
      return;
    }
    const p = this.message.result?.pagination;
    if (item?.action === 'NEXT_PAGE') {
      if (this.canPaginate && p?.nextCursor) {
        this.loadNextPage();
        return;
      }
      this.chatService.submitQuestion(item.label);
      return;
    }
    this.chatService.submitQuestion(typeof chip === 'string' ? chip : chip.label);
  }

  errorMessage(err: { code: string; message: string; details?: Record<string, unknown> | null }): string {
    if (!err.code) return err.message;
    const key = `errors.${err.code}`;
    return this.t(key, err.details ?? {}, err.message);
  }

  private t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const translated = this.transloco.translate(key, params);
    return translated && translated !== key ? translated : fallback;
  }

  private tLang(lang: string, key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const translated = this.transloco.translate(key, params, lang);
    return translated && translated !== key ? translated : fallback;
  }

  get errorKind(): 'rows' | 'retry' | 'empty' | 'generic' {
    const code = (this.message.error?.code || '').toUpperCase();
    if (code.includes('TOO_MANY') || code.includes('ROW_LIMIT')) return 'rows';
    if (code.includes('LLM') || code.includes('UNAVAILABLE') || code.includes('TIMEOUT')) return 'retry';
    if (code.includes('NO_ROW') || code.includes('EMPTY')) return 'empty';
    return 'generic';
  }

  preferredFormat(): ReportFormat {
    const formats = this.reportService.availableFormats();
    return formats.includes('xlsx') ? 'xlsx' : 'csv';
  }

  generateExplanation(): void {
    const question = this.effectiveQuestion;
    if (question) this.chatService.regenerateAnswer(question, this.message.id);
  }

  regenerate(): void {
    const question = this.effectiveQuestion || this.chatService.lastSubmittedQuestion();
    if (question) this.chatService.submitQuestion(question);
  }

  save(): void {
    this.scheduleAfterSave = false;
    this.sqlCard?.openSaveDialog();
  }

  schedule(): void {
    this.scheduleAfterSave = true;
    this.sqlCard?.openSaveDialog();
  }

  onSaved(query: SavedQuery): void {
    if (!this.scheduleAfterSave) return;
    this.scheduleAfterSave = false;
    this.scheduleTarget = query;
    this.scheduleDefaultName = this.chatService.customConversationTitle()?.slice(0, 120) || query.name || null;
    this.scheduleVisible.set(true);
  }

  async copyAnswer(): Promise<void> {
    const text = this.message.result?.answer || this.message.result?.sql || '';
    if (!text || typeof navigator === 'undefined') return;
    await navigator.clipboard.writeText(text);
  }

  exportReport(format: ReportFormat): void {
    const reportCursor = this.message.result?.pagination?.reportCursor;
    if (reportCursor && !this.message.fromHistory && !this.message.cursorExpired) {
      this.reportService.exportFromCursor(reportCursor, format, this.chatService.conversationId());
      return;
    }
    const question = this.effectiveQuestion;
    if (!question) return;
    this.reportService.create(question, format, this.chatService.conversationId());
  }

  readonly exportItems = computed<MenuItem[]>(() => {
    this.layout.locale();
    this.translationTick();
    const available = this.reportService.availableFormats();
    const items: MenuItem[] = [{
      label: this.t('common.visibleRowsCsv', {}, 'Visible rows (CSV)'),
      icon: 'pi pi-download',
      command: () => {
        const result = this.message.result;
        if (result) this.csvExport.exportCsv(result.columns, result.rows);
      }
    }];
    if (this.chartSpec() && this.tab() === 'chart') {
      items.push({
        label: this.t('common.downloadChartPng', {}, 'Chart image (PNG)'),
        icon: 'pi pi-image',
        command: () => this.resultChart?.exportPng()
      });
    }
    if (this.canExport && available.includes('csv')) {
      items.push({
        label: this.t('common.fullReportCsv', {}, 'Full report (CSV)'),
        icon: 'pi pi-file',
        command: () => this.exportReport('csv')
      });
    }
    if (this.canExport && available.includes('xlsx')) {
      items.push({
        label: this.t('common.fullReportXlsx', {}, 'Full report (XLSX)'),
        icon: 'pi pi-file-excel',
        command: () => this.exportReport('xlsx')
      });
    }
    return items;
  });
}
