import { Component } from '@angular/core';
import { CommonModule } from '@angular/common';

@Component({
  selector: 'app-activity',
  standalone: true,
  imports: [CommonModule],
  template: `<div style="padding:2rem"><h2>activity</h2><p>activity view placeholder.</p></div>`,
  styleUrls: ['./activity.component.scss']
})
export class ActivityComponent {}
