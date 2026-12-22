import { Component, EventEmitter, Output, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { ChatService, ChatSummary } from '../../core/services/chat.service';
import { LayoutService } from '../../core/services/layout.service';
import { SchemaService } from '../../core/services/schema.service';
import { isArabic } from '../../shared/directives/arabic.directive';

@Component({
  selector: 'nabeh-sidebar',
  standalone: true,
  imports: [CommonModule, ButtonModule, TranslocoPipe],
  templateUrl: './sidebar.component.html',
  styleUrls: ['./sidebar.component.scss']
})
export class SidebarComponent {
  readonly schemaService = inject(SchemaService);
  readonly chatService = inject(ChatService);
  private readonly layout = inject(LayoutService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  /** Fills the composer. The parent decides whether to send. */
  @Output() questionSelected = new EventEmitter<string>();

  /** Starts a new chat and initiates the verified question. */
  @Output() verifiedQuestionSelected = new EventEmitter<string>();

  get verifiedQueries() {
    return this.schemaService.verifiedQueries();
  }

  query = '';
  menuFor: string | null = null;
  editingId: string | null = null;
  draft = '';
  pendingDelete: ChatSummary | null = null;

  groups(): { name: string; chats: ChatSummary[] }[] {
    this.layout.locale();
    const order = ['groupPinned', 'groupToday', 'groupYesterday', 'groupPrevious7', 'groupOlder'];
    const labels: Record<string, string> = {
      groupPinned: this.t('sidebar.groupPinned', 'Pinned'),
      groupToday: this.t('sidebar.groupToday', 'Today'),
      groupYesterday: this.t('sidebar.groupYesterday', 'Yesterday'),
      groupPrevious7: this.t('sidebar.groupPrevious7', 'Previous 7 days'),
      groupOlder: this.t('sidebar.groupOlder', 'Older')
    };
    const buckets = new Map<string, ChatSummary[]>();
    const now = new Date();
    for (const chat of this.chatService.chats()) {
      const key = chat.pinned ? 'groupPinned' : this.bucketKey(new Date(chat.updatedAt), now);
      const rows = buckets.get(key) ?? [];
      rows.push(chat);
      buckets.set(key, rows);
    }
    return order.filter(key => buckets.has(key)).map(key => ({ name: labels[key], chats: buckets.get(key)! }));
  }

  private t(key: string, fallback: string): string {
    if (!this.transloco) return fallback;
    const value = this.transloco.translate(key);
    return value && value !== key ? value : fallback;
  }

  onSearch(event: Event): void {
    this.query = (event.target as HTMLInputElement).value;
    void this.chatService.refreshChats(this.query);
  }

  open(id: string): void {
    this.menuFor = null;
    void this.chatService.openChat(id);
  }

  toggleMenu(id: string): void {
    this.menuFor = this.menuFor === id ? null : id;
  }

  rename(chat: ChatSummary): void {
    this.menuFor = null;
    this.editingId = chat.conversationId;
    this.draft = chat.title;
  }

  onDraft(event: Event): void {
    this.draft = (event.target as HTMLInputElement).value;
  }

  commitRename(chat: ChatSummary): void {
    if (this.editingId !== chat.conversationId) return;
    const title = this.draft.trim().slice(0, 80);
    this.editingId = null;
    if (!title || title === chat.title) return;
    void this.chatService.renameChat(chat.conversationId, title);
  }

  cancelRename(): void {
    this.editingId = null;
  }

  pin(chat: ChatSummary): void {
    this.menuFor = null;
    void this.chatService.pinChat(chat.conversationId, !chat.pinned);
  }

  askDelete(chat: ChatSummary): void {
    this.menuFor = null;
    this.pendingDelete = chat;
  }

  confirmDelete(): void {
    const chat = this.pendingDelete;
    this.pendingDelete = null;
    if (chat) void this.chatService.deleteChat(chat.conversationId);
  }

  private bucketKey(updated: Date, now: Date): string {
    const start = new Date(now.getFullYear(), now.getMonth(), now.getDate());
    const day = new Date(updated.getFullYear(), updated.getMonth(), updated.getDate());
    const diff = Math.round((start.getTime() - day.getTime()) / 86_400_000);
    if (diff <= 0) return 'groupToday';
    if (diff === 1) return 'groupYesterday';
    if (diff < 7) return 'groupPrevious7';
    return 'groupOlder';
  }

  newChat(): void {
    this.chatService.startNewChat();
  }

  selectQuestion(question: string): void {
    this.questionSelected.emit(question);
  }

  selectVerifiedQuestion(question: string): void {
    this.verifiedQuestionSelected.emit(question);
  }

  isQuestionArabic(question: string): boolean {
    return isArabic(question);
  }
}
