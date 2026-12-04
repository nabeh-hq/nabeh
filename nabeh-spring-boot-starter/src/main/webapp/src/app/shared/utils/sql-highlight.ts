export interface SqlToken {
  text: string;
  kind: string;
}

const SQL_KEYWORDS = new Set([
  'SELECT',
  'FROM',
  'WHERE',
  'JOIN',
  'LEFT',
  'RIGHT',
  'INNER',
  'OUTER',
  'FULL',
  'CROSS',
  'ON',
  'GROUP',
  'BY',
  'ORDER',
  'AS',
  'AND',
  'OR',
  'NOT',
  'IN',
  'IS',
  'NULL',
  'DESC',
  'ASC',
  'LIMIT',
  'HAVING',
  'UNION',
  'ALL',
  'DISTINCT',
  'CASE',
  'WHEN',
  'THEN',
  'ELSE',
  'END',
  'WITH',
  'OFFSET',
  'BETWEEN',
  'LIKE',
  'EXISTS'
]);

const SQL_FUNCTIONS = new Set([
  'COUNT',
  'SUM',
  'AVG',
  'MIN',
  'MAX',
  'COALESCE',
  'ROUND',
  'CAST',
  'DATE',
  'LOWER',
  'UPPER'
]);

/**
 * Single-pass SQL tokenizer for Nabeh's `.sql-card.bare` view and live SQL editor.
 * Handles comments (`--`, `/* ... *\/`), string literals (including in-progress typing
 * on the current line), numeric literals, keywords, functions, and identifiers.
 */
export function highlightSql(sql: string): SqlToken[] {
  const tokens: SqlToken[] = [];
  const pattern = /--[^\n]*|\/\*[\s\S]*?(?:\*\/|$)|'(?:[^'\n]|'')*'?|\b\d+(?:\.\d+)?\b|\b[A-Za-z_][A-Za-z0-9_]*\b|\s+|./g;
  for (const match of (sql || '').matchAll(pattern)) {
    const text = match[0];
    let kind = '';
    if (text.startsWith('--') || text.startsWith('/*')) {
      kind = 'c';
    } else if (text.startsWith("'")) {
      kind = 's';
    } else if (/^\d/.test(text)) {
      kind = 'n';
    } else if (/^[A-Za-z_]/.test(text)) {
      const word = text.toUpperCase();
      if (SQL_KEYWORDS.has(word)) {
        kind = 'k';
      } else if (SQL_FUNCTIONS.has(word)) {
        kind = 'f';
      } else {
        kind = 'i';
      }
    }
    tokens.push({ text, kind });
  }
  return tokens;
}
