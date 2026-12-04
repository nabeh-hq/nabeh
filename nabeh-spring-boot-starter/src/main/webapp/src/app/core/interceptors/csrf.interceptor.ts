import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { CsrfService } from '../services/csrf.service';

export const csrfInterceptor: HttpInterceptorFn = (req, next) => {
  const csrfService = inject(CsrfService);
  const csrf = csrfService.getCsrf();

  if (csrf && csrf.token && (req.method === 'POST' || req.method === 'PUT' || req.method === 'DELETE')) {
    const cloned = req.clone({
      headers: req.headers.set(csrf.header, csrf.token)
    });
    return next(cloned);
  }

  return next(req);
};

