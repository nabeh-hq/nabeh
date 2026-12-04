import { Injectable } from '@angular/core';
import { ColumnMeta } from '../models/nabeh.models';

@Injectable({
  providedIn: 'root'
})
export class CsvExportService {

  exportCsv(columns: ColumnMeta[], rows: Record<string, any>[], filenamePrefix: string = 'nabeh_result'): void {
    if (!columns || !rows || columns.length === 0) return;

    const colNames = columns.map(c => c.name);
    const csvRows: string[] = [];

    // Header row (headers are strings and get the same formula-injection guard).
    csvRows.push(colNames.map(name => this.escapeCsvValue(this.sanitizeStringCell(name))).join(','));

    // Data rows
    for (const row of rows) {
      const values = colNames.map(col => {
        const val = row[col] !== undefined ? row[col] : row[col.toUpperCase()];
        if (val === null || val === undefined) {
          return '';
        }
        // Type-aware: only string cells are sanitized. A JSON number of -42 must
        // remain -42; the string "-42" is neutralized.
        const text = typeof val === 'string' ? this.sanitizeStringCell(val) : String(val);
        return this.escapeCsvValue(text);
      });
      csvRows.push(values.join(','));
    }

    const csvContent = '\uFEFF' + csvRows.join('\r\n');
    const blob = new Blob([csvContent], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = `${filenamePrefix}_${Date.now()}.csv`;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  }

  private escapeCsvValue(value: string): string {
    if (value.includes('"') || value.includes(',') || value.includes('\n') || value.includes('\r')) {
      return `"${value.replace(/"/g, '""')}"`;
    }
    return value;
  }

  /**
   * Mirrors the server-side CSV sanitizer: a string cell starting with a formula
   * trigger or a control character gets a leading apostrophe. Numeric cells never
   * reach this method.
   */
  private sanitizeStringCell(value: string): string {
    if (/^[=+\-@\t\r]/.test(value)) {
      return `'${value}`;
    }
    return value;
  }
}

