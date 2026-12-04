import { Component, ElementRef, EventEmitter, Output, ViewChild, inject, effect } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ButtonModule } from 'primeng/button';
import { UserMessageComponent } from '../user-message/user-message.component';
import { AssistantMessageComponent } from '../assistant-message/assistant-message.component';
import { ChatService } from '../../core/services/chat.service';
import { SchemaService } from '../../core/services/schema.service';
import { LayoutService } from '../../core/services/layout.service';
import { isArabic } from '../../shared/directives/arabic.directive';
import { IconComponent } from '../icon/icon.component';

const STAGES = ['INTERPRET', 'PLAN', 'GENERATE', 'VALIDATE', 'EXECUTE', 'ANSWER'] as const;

@Component({
  selector: 'nabeh-chat-messages',
  standalone: true,
  imports: [CommonModule, ButtonModule, UserMessageComponent, AssistantMessageComponent, IconComponent],
  templateUrl: './chat-messages.component.html',
  styleUrls: ['./chat-messages.component.scss']
})
export class ChatMessagesComponent {
  readonly chatService = inject(ChatService);
  readonly schemaService = inject(SchemaService);
  private readonly layout = inject(LayoutService);
  readonly messages = this.chatService.messages;
  readonly stages = STAGES;
  readonly isArabic = isArabic;

  @Output() fill = new EventEmitter<string>();
  @Output() verifiedSelected = new EventEmitter<string>();
  @ViewChild('scrollContainer') private scrollContainer?: ElementRef<HTMLElement>;

  private pinToLatest = true;
  private anchor: { height: number; top: number; count: number } | null = null;

  constructor() {
    effect(() => {
      const count = this.messages().length;
      this.chatService.isStreaming();
      this.chatService.stageLog();
      const anchor = this.anchor;
      if (anchor && count === anchor.count) return;
      this.anchor = null;
      setTimeout(() => {
        const node = this.scrollContainer?.nativeElement;
        if (!node) return;
        if (anchor) {
          node.scrollTop = node.scrollHeight - anchor.height + anchor.top;
          return;
        }
        if (this.pinToLatest) node.scrollTop = node.scrollHeight;
      }, 50);
    });
  }

  onScroll(): void {
    const el = this.scrollContainer?.nativeElement;
    if (!el) return;
    this.pinToLatest = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
  }

  loadEarlier(): void {
    const el = this.scrollContainer?.nativeElement;
    if (el) this.anchor = { height: el.scrollHeight, top: el.scrollTop, count: this.messages().length };
    void this.chatService.loadOlder();
  }

  verified() {
    return this.schemaService.verifiedQueries().slice(0, 3);
  }

  startVerified(question: string): void {
    this.verifiedSelected.emit(question);
  }

  browse(): void {
    this.layout.showCatalog();
  }

  label(stage: string): string {
    if (stage === 'GENERATE') return 'Generate SQL';
    return stage.charAt(0) + stage.slice(1).toLowerCase();
  }

  stageState(stage: string): 'done' | 'active' | 'pending' {
    const log = this.chatService.stageLog();
    const current = this.chatService.currentStage()?.stage;
    const index = STAGES.indexOf(stage as typeof STAGES[number]);
    const currentIndex = STAGES.indexOf((current || '') as typeof STAGES[number]);
    if (current === stage) return 'active';
    if (log.some(item => item.stage === stage) && currentIndex > index) return 'done';
    return 'pending';
  }

  detailFor(stage: string): string {
    return this.chatService.stageLog().find(item => item.stage === stage)?.detail ?? '';
  }

  scrollToBottom(): void {
    const el = this.scrollContainer?.nativeElement;
    if (el) el.scrollTop = el.scrollHeight;
  }
}
