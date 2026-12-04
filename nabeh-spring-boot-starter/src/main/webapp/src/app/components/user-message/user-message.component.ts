import { Component, Input } from '@angular/core';
import { CommonModule } from '@angular/common';
import { isArabic } from '../../shared/directives/arabic.directive';

@Component({
  selector: 'nabeh-user-message',
  standalone: true,
  imports: [CommonModule],
  templateUrl: './user-message.component.html',
  styleUrls: ['./user-message.component.scss']
})
export class UserMessageComponent {
  @Input({ required: true }) text!: string;

  get isTextArabic(): boolean {
    return isArabic(this.text);
  }
}
