import { Component, Input } from '@angular/core';

/**
 * Wireframe line icons. Inlined so they survive the `/nabeh/` base href,
 * which breaks SVG `<use href="#id">`.
 */
@Component({
  selector: 'nabeh-icon',
  standalone: true,
  template: `
    <svg [attr.viewBox]="name === 'logo' ? '0 0 40 40' : '0 0 24 24'" aria-hidden="true">
      @switch (name) {
        @case ('logo') {
          <path d="M8 16C8 28.5 12.5 32.5 20 32.5S32 28.5 32 16" fill="none" stroke="currentColor" stroke-width="4.2" stroke-linecap="round"/>
          <path d="M20 6.5l3.6 4.5L20 15.5 16.4 11 20 6.5Z" fill="#e8b84a"/>
        }
        @case ('chat') { <path d="M21 12a8 8 0 0 1-11.6 7.1L4 20l1-4.6A8 8 0 1 1 21 12Z"/> }
        @case ('table') { <rect x="3" y="4" width="18" height="16" rx="2"/><path d="M3 10h18M9 4v16"/> }
        @case ('star') { <path d="m12 3 2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9L12 3Z"/> }
        @case ('file') { <path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8l-5-5Z"/><path d="M14 3v5h5M9 13h6M9 17h6"/> }
        @case ('gear') { <circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M19.1 4.9 17 7M7 17l-2.1 2.1"/> }
        @case ('search') { <circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/> }
        @case ('check') { <path d="m5 12 5 5L20 7"/> }
        @case ('cal') { <rect x="3" y="5" width="18" height="16" rx="2"/><path d="M3 10h18M8 3v4M16 3v4"/> }
        @case ('send') { <path d="M12 19V5M5 12l7-7 7 7"/> }
        @case ('download') { <path d="M12 4v11m0 0-4-4m4 4 4-4M5 20h14"/> }
        @case ('refresh') { <path d="M20 11A8 8 0 0 0 5.6 7M4 4v4h4M4 13a8 8 0 0 0 14.4 4M20 20v-4h-4"/> }
        @case ('stop') { <rect x="6" y="6" width="12" height="12" rx="2"/> }
        @case ('plus') { <path d="M12 5v14M5 12h14"/> }
        @case ('shield') { <path d="M12 3 4 6v6c0 4.5 3.2 8 8 9 4.8-1 8-4.5 8-9V6l-8-3Z"/><path d="m9 12 2 2 4-4"/> }
        @case ('code') { <path d="m8 8-5 4 5 4M16 8l5 4-5 4M14 5l-4 14"/> }
        @case ('pulse') { <path d="M3 12h4l3-8 4 16 3-8h4"/> }
        @case ('panel') { <rect x="3" y="4" width="18" height="16" rx="2"/><path d="M9 4v16"/> }
        @case ('copy') { <rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V6a2 2 0 0 1 2-2h9"/> }
        @case ('trash') { <path d="M4 7h16M9 7V5h6v2M8 7l1 13h6l1-13"/> }
        @case ('play') { <path d="m8 5 12 7-12 7V5Z"/> }
        @case ('edit') { <path d="M4 20h4L18.5 9.5a2.1 2.1 0 0 0-3-3L5 17l-1 3Z"/><path d="m13.5 6.5 3 3"/> }
        @case ('filter') { <path d="M3 6h18M7 12h10M10 18h4"/> }
        @case ('lock') { <rect x="4" y="11" width="16" height="10" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/> }
        @case ('users') { <path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 0 0-3-3.87"/> }
        @case ('chevron-down') { <path d="m6 9 6 6 6-6"/> }
        @case ('globe') { <circle cx="12" cy="12" r="9"/><path d="M12 3v18M3 12h18"/> }
      }
    </svg>
  `,
  styles: [`
    :host { display: inline-flex; width: 1em; height: 1em; flex: none; }
    svg { width: 100%; height: 100%; fill: none; stroke: currentColor; stroke-width: 2; stroke-linecap: round; stroke-linejoin: round; }
  `]
})
export class IconComponent {
  @Input({ required: true }) name!: string;
}
