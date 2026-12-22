import { Component, ElementRef, HostListener, afterRenderEffect, inject, untracked, viewChild } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { CheckboxModule } from 'primeng/checkbox';
import { TextareaModule } from 'primeng/textarea';
import { ChatService } from '../../core/services/chat.service';
import { LayoutService } from '../../core/services/layout.service';
import { isArabic } from '../../shared/directives/arabic.directive';

@Component({
  selector: 'nabeh-chat-input',
  standalone: true,
  imports: [CommonModule, FormsModule, ButtonModule, CheckboxModule, TextareaModule, TranslocoPipe],
  templateUrl: './chat-input.component.html',
  styleUrls: ['./chat-input.component.scss']
})
export class ChatInputComponent {
  readonly chatService = inject(ChatService);
  readonly layout = inject(LayoutService);
  readonly isStreaming = this.chatService.isStreaming;
  settingsOpen = false;

  toggleSettings(event: Event): void {
    event.stopPropagation();
    this.settingsOpen = !this.settingsOpen;
  }

  @HostListener('document:click')
  closeSettings(): void {
    this.settingsOpen = false;
  }

  @HostListener('document:keydown.escape')
  closeSettingsOnEscape(): void {
    this.settingsOpen = false;
  }

  readonly textareaRef = viewChild<ElementRef<HTMLTextAreaElement>>('textareaRef');

  readonly questionText = this.chatService.draftQuestion;

  constructor() {
    afterRenderEffect(() => {
      const value = this.questionText();
      const focusToken = this.chatService.pendingDraftFocus();
      const el = this.textareaRef()?.nativeElement;
      if (!el) return;

      if (el.value !== value) {
        el.value = value;
      }
      if (!value) {
        el.style.height = 'auto';
      } else if (focusToken > 0) {
        this.adjustHeight(el);
      }

      if (focusToken > 0) {
        untracked(() => this.chatService.consumeDraftFocus());
        if (!el.disabled) {
          el.focus();
          el.setSelectionRange(value.length, value.length);
        }
      }
    });
  }

  get isArabicInput(): boolean {
    return isArabic(this.questionText());
  }

  onKeyDown(event: KeyboardEvent): void {
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      this.onSubmit();
    }
  }

  onInput(event: Event): void {
    const target = event.target as HTMLTextAreaElement;
    this.questionText.set(target.value);
    this.adjustHeight(target);
  }

  private adjustHeight(el: HTMLTextAreaElement): void {
    el.style.height = 'auto';
    el.style.height = Math.min(el.scrollHeight, 140) + 'px';
  }

  async onSubmit(event?: Event): Promise<void> {
    event?.preventDefault();
    const q = this.questionText().trim();
    if (!q || this.isStreaming()) return;

    this.chatService.clearDraftQuestion();
    const el = this.textareaRef()?.nativeElement;
    if (el) {
      el.value = '';
      el.style.height = 'auto';
    }

    await this.chatService.submitQuestion(q);
    this.textareaRef()?.nativeElement?.focus();
  }

  setQuestion(q: string): void {
    if (!q) {
      this.chatService.clearDraftQuestion();
      const el = this.textareaRef()?.nativeElement;
      if (el) {
        el.value = '';
        el.style.height = 'auto';
      }
      return;
    }
    this.chatService.setDraftQuestion(q);
    const el = this.textareaRef()?.nativeElement;
    if (el) {
      el.value = q;
      this.adjustHeight(el);
      if (!el.disabled) {
        el.focus();
        el.setSelectionRange(q.length, q.length);
      }
      this.chatService.consumeDraftFocus();
    }
  }
}

