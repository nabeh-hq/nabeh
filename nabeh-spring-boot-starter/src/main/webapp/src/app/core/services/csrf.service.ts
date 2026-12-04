import { Injectable } from '@angular/core';

export interface CsrfInfo {
  header: string;
  token: string;
}

@Injectable({
  providedIn: 'root'
})
export class CsrfService {

  getCsrf(): CsrfInfo | null {
    if (typeof document === 'undefined') return null;

    const metaToken = document.querySelector('meta[name="_csrf"]');
    if (metaToken) {
      const metaHeader = document.querySelector('meta[name="_csrf_header"]');
      const token = metaToken.getAttribute('content');
      if (token) {
        return {
          header: metaHeader?.getAttribute('content') || 'X-XSRF-TOKEN',
          token
        };
      }
    }

    const match = document.cookie.match(new RegExp('(^|;\\s*)(XSRF-TOKEN)=([^;]*)'));
    if (match && match[3]) {
      return {
        header: 'X-XSRF-TOKEN',
        token: decodeURIComponent(match[3])
      };
    }

    return null;
  }

  getHeaders(customHeaders: Record<string, string> = {}): Record<string, string> {
    const headers: Record<string, string> = {
      'Content-Type': 'application/json',
      'Accept': 'application/json, text/event-stream',
      ...customHeaders
    };

    const csrf = this.getCsrf();
    if (csrf && csrf.token) {
      headers[csrf.header] = csrf.token;
    }

    return headers;
  }
}

