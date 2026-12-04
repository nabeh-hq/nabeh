import { Component } from '@angular/core';
import { CommonModule } from '@angular/common';

@Component({
  selector: 'app-setup',
  standalone: true,
  imports: [CommonModule],
  template: `<div style="padding:2rem"><h2>Setup</h2><p>Configure Nabeh (first-run wizard placeholder).</p></div>`,
  styleUrls: ['./setup.component.scss']
})
export class SetupComponent {}
