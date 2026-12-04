import { Injectable, inject, signal, computed } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { ApiService } from './api.service';
import { SanitizedSchemaResponse, SanitizedTableDto, VerifiedQuery } from '../models/nabeh.models';
import { catchError, of, tap } from 'rxjs';

@Injectable({
  providedIn: 'root'
})
export class SchemaService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);

  readonly schema = signal<SanitizedSchemaResponse | null>(null);
  readonly isLoading = signal<boolean>(false);
  readonly error = signal<string | null>(null);
  readonly searchQuery = signal<string>('');
  readonly selectedTableName = signal<string | null>(null);

  readonly catalog = computed(() => this.schema()?.catalog || 'Default');
  readonly dialect = computed(() => (this.schema()?.dialect || 'SQL').toUpperCase());
  readonly verifiedQueries = computed<VerifiedQuery[]>(() => this.schema()?.verifiedQueries || []);

  readonly filteredTables = computed<SanitizedTableDto[]>(() => {
    const tables = this.schema()?.tables || [];
    const query = this.searchQuery().trim().toLowerCase();
    if (!query) return tables;

    return tables.filter(t => {
      if (t.name.toLowerCase().includes(query)) return true;
      if (t.description && t.description.toLowerCase().includes(query)) return true;
      if (t.columns && t.columns.some(c => c.name.toLowerCase().includes(query))) return true;
      return false;
    });
  });

  loadSchema(): void {
    this.isLoading.set(true);
    this.error.set(null);

    this.http.get<SanitizedSchemaResponse>(this.api.schemaUrl).pipe(
      tap(data => {
        this.schema.set(data);
        this.isLoading.set(false);
      }),
      catchError(err => {
        console.error('Failed to load semantic schema:', err);
        this.error.set('Failed to load schema');
        this.isLoading.set(false);
        return of(null);
      })
    ).subscribe();
  }

  setSearchQuery(q: string): void {
    this.searchQuery.set(q);
  }

  selectTable(name: string): void {
    this.selectedTableName.set(name);
  }
}

