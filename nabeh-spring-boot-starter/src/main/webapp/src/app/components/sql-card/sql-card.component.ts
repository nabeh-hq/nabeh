import { Component, EventEmitter, Input, Output, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ButtonModule } from 'primeng/button';
import { CheckboxModule } from 'primeng/checkbox';
import { DialogModule } from 'primeng/dialog';
import { InputTextModule } from 'primeng/inputtext';
import { ChatService } from '../../core/services/chat.service';
import { SavedQueryService, invalidSqlViolations, requestErrorDetail } from '../../core/services/saved-query.service';
import { SavedQuery, SavedQueryViolation } from '../../core/models/saved-query.models';
import { isArabic } from '../../shared/directives/arabic.directive';
import { SqlToken, highlightSql } from '../../shared/utils/sql-highlight';

@Component({
  selector: 'nabeh-sql-card',
  standalone: true,
  imports: [CommonModule, FormsModule, ButtonModule, CheckboxModule, DialogModule, InputTextModule],
  templateUrl: './sql-card.component.html',
  styleUrls: ['./sql-card.component.scss']
})
export class SqlCardComponent {
  private readonly chatService = inject(ChatService);
  readonly savedQueryService = inject(SavedQueryService);

  @Input({ required: true }) sql!: string;
  @Input() explanation?: string | null;
  @Input() question?: string;
  /** Hides the card chrome so the result tabs can own copy, save, and feedback. */
  @Input() bare = false;
  @Input() explicitRowLimit = false;
  @Output() saved = new EventEmitter<SavedQuery>();

  readonly isCopied = signal<boolean>(false);

  get sqlTokens(): SqlToken[] {
    return highlightSql(this.sql || '');
  }
  readonly feedbackRating = signal<'POSITIVE' | 'NEGATIVE' | null>(null);
  readonly isSubmittingFeedback = signal<boolean>(false);

  // Save dialog (§9.1)
  readonly saveDialogVisible = signal(false);
  readonly isSaving = signal(false);
  readonly saveViolations = signal<SavedQueryViolation[]>([]);
  saveName = '';
  includeLimit = true;

  get isExplanationArabic(): boolean {
    return isArabic(this.explanation);
  }

  /** Trailing plain `LIMIT n` (no OFFSET, not in a subquery) — shown as a choice. */
  get trailingLimit(): number | null {
    const match = /LIMIT\s+(\d+)\s*;?\s*$/i.exec(this.sql ?? '');
    return match ? Number(match[1]) : null;
  }

  openSaveDialog(): void {
    const chatTitle = this.chatService.customConversationTitle();
    if (chatTitle) {
      this.saveName = chatTitle.slice(0, 120);
    } else {
      const source = (this.explanation || this.question || '').trim();
      this.saveName = source.slice(0, 60);
    }
    this.includeLimit = this.trailingLimit !== null && !this.explicitRowLimit;
    this.saveViolations.set([]);
    this.saveDialogVisible.set(true);
  }

  saveQuery(): void {
    const name = this.saveName.trim();
    if (!name || this.isSaving()) return;

    this.isSaving.set(true);
    this.savedQueryService
      .save({
        name,
        sql: this.sql,
        stripTrailingLimit: this.trailingLimit !== null ? this.includeLimit : false
      })
      .subscribe({
        next: query => {
          this.isSaving.set(false);
          this.saveDialogVisible.set(false);
          this.saved.emit(query);
        },
        error: (error: unknown) => {
          this.isSaving.set(false);
          const violations = invalidSqlViolations(error);
          this.saveViolations.set(
            violations.length
              ? violations
              : [{ code: 'ERROR', message: requestErrorDetail(error) }]
          );
        }
      });
  }

  async copySql(): Promise<void> {
    if (!this.sql || typeof navigator === 'undefined') return;

    try {
      await navigator.clipboard.writeText(this.sql);
      this.isCopied.set(true);
      setTimeout(() => this.isCopied.set(false), 2000);
    } catch (err) {
      console.error('Failed to copy SQL:', err);
    }
  }

  async submitFeedback(rating: 'POSITIVE' | 'NEGATIVE', comment?: string): Promise<void> {
    const q = this.question || this.chatService.lastSubmittedQuestion();
    if (!q || !this.sql || this.feedbackRating() !== null || this.isSubmittingFeedback()) return;

    this.isSubmittingFeedback.set(true);
    const success = await this.chatService.sendFeedback(q, this.sql, rating, comment);
    if (success) {
      this.feedbackRating.set(rating);
    }
    this.isSubmittingFeedback.set(false);
  }
}

