import { Component } from '@angular/core';
import { CommonModule } from '@angular/common';

@Component({
  selector: 'app-health',
  standalone: true,
  imports: [CommonModule],
  template: `<div style="padding:2rem"><h2>health</h2><p>health view placeholder.</p></div>`,
  styleUrls: ['./health.component.scss']
})
export class HealthComponent {}
