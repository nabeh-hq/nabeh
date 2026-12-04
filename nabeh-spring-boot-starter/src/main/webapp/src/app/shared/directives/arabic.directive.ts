import { Directive, ElementRef, Input, OnChanges, SimpleChanges } from '@angular/core';

export function isArabic(text: string | null | undefined): boolean {
  if (!text) return false;
  return /[\u0600-\u06FF]/.test(text);
}

@Directive({
  selector: '[nabehArabic]',
  standalone: true
})
export class ArabicDirective implements OnChanges {
  @Input('nabehArabic') text: string | null | undefined = '';

  constructor(private readonly el: ElementRef<HTMLElement>) {}

  ngOnChanges(changes: SimpleChanges): void {
    if ('text' in changes) {
      this.updateDirection();
    }
  }

  private updateDirection(): void {
    if (isArabic(this.text)) {
      this.el.nativeElement.setAttribute('dir', 'rtl');
    } else {
      this.el.nativeElement.removeAttribute('dir');
    }
  }
}

