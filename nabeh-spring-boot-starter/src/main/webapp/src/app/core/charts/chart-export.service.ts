import { Injectable } from '@angular/core';

/**
 * Exports a rendered Chart.js canvas as a solid-background PNG (2×/DPR crisp)
 * so dark-mode labels never vanish on transparent viewers.
 */
@Injectable({
  providedIn: 'root'
})
export class ChartExportService {
  exportCanvasAsPng(
    canvas: HTMLCanvasElement | null | undefined,
    backgroundColor: string,
    filePrefix = 'nabeh-chart'
  ): boolean {
    if (!canvas || typeof document === 'undefined' || canvas.width === 0 || canvas.height === 0) {
      return false;
    }

    const dpr = typeof window !== 'undefined' && window.devicePixelRatio > 0 ? window.devicePixelRatio : 1;
    const pad = Math.round(16 * dpr);
    const offscreen = document.createElement('canvas');
    offscreen.width = canvas.width + pad * 2;
    offscreen.height = canvas.height + pad * 2;

    const ctx = offscreen.getContext('2d');
    if (!ctx) {
      return false;
    }

    ctx.fillStyle = backgroundColor || '#ffffff';
    ctx.fillRect(0, 0, offscreen.width, offscreen.height);
    ctx.drawImage(canvas, pad, pad);

    const filename = `${filePrefix}-${formatTimestamp(new Date())}.png`;

    if (typeof offscreen.toBlob === 'function') {
      offscreen.toBlob(blob => {
        if (!blob) return;
        const url = URL.createObjectURL(blob);
        try {
          triggerDownload(url, filename);
        } finally {
          setTimeout(() => URL.revokeObjectURL(url), 1000);
        }
      }, 'image/png');
      return true;
    }

    const dataUrl = offscreen.toDataURL('image/png');
    triggerDownload(dataUrl, filename);
    return true;
  }
}

function triggerDownload(href: string, filename: string): void {
  const link = document.createElement('a');
  link.href = href;
  link.download = filename;
  link.style.display = 'none';
  document.body.appendChild(link);
  try {
    link.click();
  } finally {
    document.body.removeChild(link);
  }
}

function formatTimestamp(d: Date): string {
  const p = (n: number) => String(n).padStart(2, '0');
  return (
    `${d.getFullYear()}${p(d.getMonth() + 1)}${p(d.getDate())}` +
    `-${p(d.getHours())}${p(d.getMinutes())}${p(d.getSeconds())}`
  );
}
