import { Component, Input, computed, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TableModule } from 'primeng/table';
import { ColumnMeta } from '../../core/models/nabeh.models';
import { CsvExportService } from '../../core/services/csv-export.service';

export interface IndexedRow {
  row: Record<string, any>;
  originalIndex: number;
}

@Component({
  selector: 'nabeh-data-table',
  standalone: true,
  imports: [CommonModule, TableModule],
  templateUrl: './data-table.component.html',
  styleUrls: ['./data-table.component.scss']
})
export class DataTableComponent {
  private readonly csvExportService = inject(CsvExportService);

  private readonly _columns = signal<ColumnMeta[]>([]);
  private readonly _rows = signal<Record<string, any>[]>([]);
  private readonly _filterQuery = signal<string>('');
  private readonly _sortField = signal<string | null>(null);
  private readonly _sortDir = signal<'asc' | 'desc'>('asc');

  @Input({ required: true })
  set columns(value: ColumnMeta[]) {
    this._columns.set(value ?? []);
  }
  get columns(): ColumnMeta[] {
    return this._columns();
  }

  @Input({ required: true })
  set rows(value: Record<string, any>[]) {
    this._rows.set(value ?? []);
  }
  get rows(): Record<string, any>[] {
    return this._rows();
  }

  @Input() rowCount?: number;
  @Input() scrollHeight = '480px';
  @Input() showRowIndex = true;
  @Input() startOffset = 0;

  @Input()
  set filterQuery(value: string) {
    this._filterQuery.set(value ?? '');
  }
  get filterQuery(): string {
    return this._filterQuery();
  }

  get sortField(): string | null {
    return this._sortField();
  }
  set sortField(value: string | null) {
    this._sortField.set(value);
  }

  get sortDir(): 'asc' | 'desc' {
    return this._sortDir();
  }
  set sortDir(value: 'asc' | 'desc') {
    this._sortDir.set(value);
  }

  readonly numericColumns = computed<Set<string>>(() => {
    const cols = this._columns();
    const rows = this._rows();
    const set = new Set<string>();
    if (!rows.length) return set;
    const sampleLimit = Math.min(rows.length, 100);
    for (const col of cols) {
      let nonEmpty = 0;
      let numeric = 0;
      for (let i = 0; i < sampleLimit; i++) {
        const val = this.raw(rows[i], col.name);
        if (val === null || val === undefined || val === '') continue;
        nonEmpty++;
        if (Number.isFinite(this.asNumber(val))) {
          numeric++;
        }
      }
      if (nonEmpty > 0 && numeric / nonEmpty >= 0.6) {
        set.add(col.name);
      }
    }
    return set;
  });

  readonly indexedRowsSignal = computed<IndexedRow[]>(() =>
    this._rows().map((row, originalIndex) => ({ row, originalIndex }))
  );

  readonly filteredIndexedRowsSignal = computed<IndexedRow[]>(() => {
    const entries = this.indexedRowsSignal();
    if (!entries.length) return [];
    const query = this._filterQuery().trim().toLowerCase();
    if (!query) return entries;
    const cols = this._columns();
    return entries.filter(({ row }) =>
      cols.some(col => this.getCellValue(row, col.name).toLowerCase().includes(query))
    );
  });

  readonly sortedIndexedRowsSignal = computed<IndexedRow[]>(() => {
    const entries = this.filteredIndexedRowsSignal();
    const field = this._sortField();
    if (!field || !entries.length) return entries;
    const dir = this._sortDir() === 'asc' ? 1 : -1;
    return [...entries].sort((a, b) => this.compare(this.raw(a.row, field), this.raw(b.row, field)) * dir);
  });

  readonly filteredRowsSignal = computed<Record<string, any>[]>(() =>
    this.filteredIndexedRowsSignal().map(entry => entry.row)
  );

  readonly sortedRowsSignal = computed<Record<string, any>[]>(() =>
    this.sortedIndexedRowsSignal().map(entry => entry.row)
  );

  get totalRows(): number {
    return this.rowCount !== undefined ? this.rowCount : this._rows().length;
  }

  get sortedIndexedRows(): IndexedRow[] {
    return this.sortedIndexedRowsSignal();
  }

  get filteredRows(): Record<string, any>[] {
    return this.filteredRowsSignal();
  }

  get sortedRows(): Record<string, any>[] {
    return this.sortedRowsSignal();
  }

  get filteredRowCount(): number {
    return this.sortedIndexedRowsSignal().length;
  }

  get useVirtualScroll(): boolean {
    return this.sortedIndexedRowsSignal().length > 100;
  }

  isNumeric(col: ColumnMeta): boolean {
    return this.numericColumns().has(col.name);
  }

  colTypeIcon(col: ColumnMeta): string {
    const type = (col.typeName || '').toLowerCase();
    const name = col.name.toLowerCase();
    if (type.includes('date') || type.includes('time') || type.includes('timestamp') || name.includes('date') || name.endsWith('_at')) {
      return '📅';
    }
    if (name.includes('price') || name.includes('amount') || name.includes('cost') || name.includes('revenue') || name.includes('salary') || name.includes('total') || name.includes('budget')) {
      return '$';
    }
    if (this.isNumeric(col)) {
      return '#';
    }
    if (type.includes('bool')) {
      return '✓';
    }
    return 'Aa';
  }

  sortState(col: ColumnMeta): 'ascending' | 'descending' | 'none' {
    if (this._sortField() !== col.name) return 'none';
    return this._sortDir() === 'asc' ? 'ascending' : 'descending';
  }

  toggleSort(col: ColumnMeta): void {
    if (this._sortField() === col.name) {
      this._sortDir.set(this._sortDir() === 'asc' ? 'desc' : 'asc');
    } else {
      this._sortField.set(col.name);
      this._sortDir.set(this.isNumeric(col) ? 'desc' : 'asc');
    }
  }

  isNullValue(row: Record<string, any>, colName: string): boolean {
    const val = this.raw(row, colName);
    return val === null || val === undefined;
  }

  getCellValue(row: Record<string, any>, colName: string): string {
    const val = this.raw(row, colName);
    if (val === null || val === undefined) return '';
    return String(val);
  }

  downloadCsv(): void {
    this.csvExportService.exportCsv(this._columns(), this._rows());
  }

  private raw(row: Record<string, any>, colName: string): unknown {
    return row[colName] !== undefined ? row[colName] : row[colName.toUpperCase()];
  }

  private asNumber(value: unknown): number {
    if (typeof value === 'number') return value;
    if (typeof value !== 'string') return NaN;
    const cleaned = value.replace(/,/g, '').trim();
    return cleaned === '' ? NaN : Number(cleaned);
  }

  private compare(a: unknown, b: unknown): number {
    const an = this.asNumber(a);
    const bn = this.asNumber(b);
    if (Number.isFinite(an) && Number.isFinite(bn)) return an - bn;
    return String(a ?? '').localeCompare(String(b ?? ''), undefined, { numeric: true, sensitivity: 'base' });
  }
}
