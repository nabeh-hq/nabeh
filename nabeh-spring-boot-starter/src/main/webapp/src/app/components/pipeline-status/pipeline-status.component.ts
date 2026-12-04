import { Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ProgressSpinnerModule } from 'primeng/progressspinner';
import { BadgeModule } from 'primeng/badge';
import { ChatService } from '../../core/services/chat.service';

@Component({
  selector: 'nabeh-pipeline-status',
  standalone: true,
  imports: [CommonModule, ProgressSpinnerModule, BadgeModule],
  templateUrl: './pipeline-status.component.html',
  styleUrls: ['./pipeline-status.component.scss']
})
export class PipelineStatusComponent {
  readonly chatService = inject(ChatService);
  readonly currentStage = this.chatService.currentStage;
}

