import { SanitizedSchemaResponse } from '../models/nabeh.models';
import {
  buildSemanticIndex,
  classifyColumns,
  extractSqlProjections,
  hasSqlAggregation,
  parseNumericValue,
  parseTemporalOrderKey,
  sanitizeSql
} from './column-classifier';

const RETAIL_SCHEMA: SanitizedSchemaResponse = {
  catalog: 'retail_demo',
  dialect: 'mysql',
  verifiedQueries: [],
  tables: [
    {
      name: 'customers',
      columns: [
        { name: 'customer_id', type: 'integer', pk: true },
        { name: 'city', type: 'varchar' },
        { name: 'full_name', type: 'varchar' }
      ]
    },
    {
      name: 'orders',
      columns: [
        { name: 'order_id', type: 'integer', pk: true },
        { name: 'customer_id', type: 'integer' },
        { name: 'status', type: 'varchar' },
        { name: 'total_amount', type: 'decimal', unit: 'currency' },
        { name: 'ordered_at', type: 'datetime' }
      ]
    },
    {
      name: 'products',
      columns: [
        { name: 'product_id', type: 'integer', pk: true },
        { name: 'sku', type: 'varchar' },
        { name: 'product_name', type: 'varchar' },
        { name: 'unit_price', type: 'decimal', unit: 'currency' }
      ]
    }
  ]
};

const FREIGHT_SCHEMA: SanitizedSchemaResponse = {
  catalog: 'freight_ops',
  dialect: 'postgres',
  verifiedQueries: [],
  tables: [
    {
      name: 'countries',
      columns: [
        { name: 'country_id', type: 'integer', pk: true },
        { name: 'iso_code', type: 'varchar' }
      ]
    },
    {
      name: 'hubs',
      columns: [
        { name: 'hub_id', type: 'integer', pk: true },
        { name: 'hub_code', type: 'varchar' },
        { name: 'hub_name', type: 'varchar' }
      ]
    },
    {
      name: 'invoices',
      columns: [
        { name: 'invoice_id', type: 'integer', pk: true },
        { name: 'total_amount', type: 'decimal', unit: 'EGP' },
        { name: 'amount', type: 'decimal', unit: 'EGP' }
      ]
    },
    {
      name: 'warehouse_bins',
      columns: [
        { name: 'bin_id', type: 'integer', pk: true },
        { name: 'bin_code', type: 'varchar' }
      ]
    },
    {
      name: 'fuel_logs',
      columns: [
        { name: 'fuel_log_id', type: 'integer', pk: true },
        { name: 'vehicle_id', type: 'integer' },
        { name: 'liters', type: 'decimal' },
        { name: 'logged_on', type: 'date' }
      ]
    }
  ]
};

describe('column-classifier', () => {
  it('handles vendor SQL typeNames across Postgres, MySQL, Oracle, SQL Server, and H2', () => {
    const cols = [
      { name: 'ts_pg', typeName: 'timestamptz' },
      { name: 'ts_mssql', typeName: 'DATETIME2(7)' },
      { name: 'flag_pg', typeName: 'bool' },
      { name: 'flag_mysql', typeName: 'TINYINT(1)' },
      { name: 'flag_mssql', typeName: 'BIT' },
      { name: 'val_ora', typeName: 'NUMBER(12,2)' },
      { name: 'val_mysql', typeName: 'DECIMAL(10,2) UNSIGNED' },
      { name: 'val_mssql', typeName: 'MONEY' },
      { name: 'val_pg', typeName: 'int4' },
      { name: 'val_h2', typeName: 'BIGINT' }
    ];
    const rows = [
      { ts_pg: '2026-01-01T10:00:00Z', ts_mssql: '2026-01-01T10:00:00', flag_pg: true, flag_mysql: 1, flag_mssql: 0, val_ora: 10.5, val_mysql: 20.1, val_mssql: 55.0, val_pg: 3, val_h2: 4 },
      { ts_pg: '2026-01-02T10:00:00Z', ts_mssql: '2026-01-02T10:00:00', flag_pg: false, flag_mysql: 0, flag_mssql: 1, val_ora: 12.0, val_mysql: 22.4, val_mssql: 60.0, val_pg: 5, val_h2: 8 }
    ];
    const result = classifyColumns(cols, rows, '', buildSemanticIndex(null));
    const byName = new Map(result.map(c => [c.name, c]));

    expect(byName.get('ts_pg')?.role).toBe('temporal');
    expect(byName.get('ts_mssql')?.role).toBe('temporal');
    expect(byName.get('flag_pg')?.role).toBe('category');
    expect(byName.get('flag_mysql')?.role).toBe('category');
    expect(byName.get('flag_mssql')?.role).toBe('category');
    expect(byName.get('val_ora')?.role).toBe('measure');
    expect(byName.get('val_mysql')?.role).toBe('measure');
    expect(byName.get('val_mssql')?.role).toBe('measure');
    expect(byName.get('val_pg')?.role).toBe('measure');
    expect(byName.get('val_h2')?.role).toBe('measure');
  });

  it('classifies domain codes, sku, zip, postal_code, port, and version as category (not identifier)', () => {
    const cols = [
      { name: 'hub_code', typeName: 'varchar' },
      { name: 'iso_code', typeName: 'varchar' },
      { name: 'bin_code', typeName: 'varchar' },
      { name: 'sku', typeName: 'varchar' },
      { name: 'port', typeName: 'varchar' },
      { name: 'zip', typeName: 'varchar' },
      { name: 'postal_code', typeName: 'varchar' },
      { name: 'version', typeName: 'varchar' },
      { name: 'plate_number', typeName: 'varchar' }
    ];
    const rows = [
      { hub_code: 'CAI', iso_code: 'EG', bin_code: 'A-01', sku: 'EL-101', port: 'Alexandria', zip: '00421', postal_code: '11511', version: 'v2', plate_number: 'ABC-123' },
      { hub_code: 'DXB', iso_code: 'AE', bin_code: 'B-02', sku: 'HM-202', port: 'Jebel Ali', zip: '00991', postal_code: '22000', version: 'v3', plate_number: 'XYZ-789' }
    ];
    for (const schema of [FREIGHT_SCHEMA, null]) {
      const result = classifyColumns(cols, rows, '', buildSemanticIndex(schema));
      for (const c of result) {
        expect(c.role).withContext(`${c.name} (schema=${schema?.catalog ?? 'null'})`).toBe('category');
      }
    }
  });

  it('demotes narrow surrogate keys and PII value patterns to identifier', () => {
    const cols = [
      { name: 'order_id', typeName: 'int' },
      { name: 'uuid_val', typeName: 'varchar' },
      { name: 'contact', typeName: 'varchar' },
      { name: 'website', typeName: 'varchar' },
      { name: 'tel_val', typeName: 'varchar' },
      { name: 'account_code', typeName: 'varchar' },
      { name: 'ssn', typeName: 'varchar' },
      { name: 'iban', typeName: 'varchar' }
    ];
    const rows = [
      {
        order_id: 1,
        uuid_val: '550e8400-e29b-41d4-a716-446655440000',
        contact: 'a@example.com',
        website: 'https://example.com/a',
        tel_val: '+201012345678',
        account_code: '00421',
        ssn: '123-45-6789',
        iban: 'EG380019000500000000263180002'
      },
      {
        order_id: 2,
        uuid_val: '6ba7b810-9dad-11d1-80b4-00c04fd430c8',
        contact: 'b@example.com',
        website: 'https://example.com/b',
        tel_val: '+201098765432',
        account_code: '00422',
        ssn: '987-65-4321',
        iban: 'EG380019000500000000263180003'
      }
    ];
    const result = classifyColumns(cols, rows, '', buildSemanticIndex(RETAIL_SCHEMA));
    const byName = new Map(result.map(c => [c.name, c]));

    expect(byName.get('order_id')?.role).toBe('identifier');
    expect(byName.get('uuid_val')?.role).toBe('identifier');
    expect(byName.get('contact')?.role).toBe('identifier');
    expect(byName.get('website')?.role).toBe('identifier');
    expect(byName.get('tel_val')?.role).toBe('identifier');
    expect(byName.get('ssn')?.role).toBe('identifier');
    expect(byName.get('iban')?.role).toBe('identifier');
    // Leading zero "00421" is rejected as a number, and account_code is NOT in narrow ID regex -> category
    expect(parseNumericValue('00421')).toBeNull();
    expect(parseNumericValue('+201012345678')).toBeNull();
    expect(byName.get('account_code')?.role).toBe('category');
  });

  it('uses unambiguous pk rule (column marked pk in one table and non-pk in another is NOT demoted)', () => {
    const schema: SanitizedSchemaResponse = {
      catalog: 'mixed',
      dialect: 'postgres',
      verifiedQueries: [],
      tables: [
        { name: 'a', columns: [{ name: 'rank_key', type: 'integer', pk: true }] },
        { name: 'b', columns: [{ name: 'rank_key', type: 'integer', pk: false }] },
        { name: 'c', columns: [{ name: 'unique_pk', type: 'integer', pk: true }] }
      ]
    };
    const idx = buildSemanticIndex(schema);
    expect(idx.unambiguousPkNames.has('rank_key')).toBeFalse();
    expect(idx.unambiguousPkNames.has('unique_pk')).toBeTrue();

    const cols = [
      { name: 'rank_key', typeName: 'int' },
      { name: 'unique_pk', typeName: 'int' }
    ];
    const rows = [
      { rank_key: 1, unique_pk: 10 },
      { rank_key: 2, unique_pk: 20 }
    ];
    const classified = classifyColumns(cols, rows, '', idx);
    expect(classified[0].role).toBe('measure');
    expect(classified[1].role).toBe('identifier');
  });

  it('probes ISO dates, YYYY-MM, quarters, 1-digit/2-digit weeks, calendar integers, and EN/AR month names', () => {
    const cols = [
      { name: 'd', typeName: 'varchar' },
      { name: 'm', typeName: 'varchar' },
      { name: 'q', typeName: 'varchar' },
      { name: 'w1', typeName: 'varchar' },
      { name: 'w2', typeName: 'varchar' },
      { name: 'period_year', typeName: 'int' },
      { name: 'month_num', typeName: 'int' },
      { name: 'qtr', typeName: 'int' },
      { name: 'en_month', typeName: 'varchar' },
      { name: 'ar_month', typeName: 'varchar' }
    ];
    const rows = [
      { d: '2026-01-15', m: '2026-01', q: '2026-Q1', w1: '2026-W1', w2: '2026-W02', period_year: 2024, month_num: 1, qtr: 1, en_month: 'Feb', ar_month: 'فبراير' },
      { d: '2026-02-15', m: '2026-02', q: '2026-Q2', w1: '2026-W9', w2: '2026-W10', period_year: 2025, month_num: 2, qtr: 2, en_month: 'Jan', ar_month: 'يناير' }
    ];
    const res = classifyColumns(cols, rows, '', buildSemanticIndex(null));
    const map = new Map(res.map(c => [c.name, c]));

    expect(map.get('d')?.temporalGranularity).toBe('day');
    expect(map.get('m')?.temporalGranularity).toBe('month');
    expect(map.get('q')?.temporalGranularity).toBe('quarter');
    expect(map.get('w1')?.temporalGranularity).toBe('week');
    expect(map.get('w2')?.temporalGranularity).toBe('week');
    expect(map.get('period_year')?.temporalGranularity).toBe('year');
    expect(map.get('month_num')?.temporalGranularity).toBe('month_of_year');
    expect(map.get('qtr')?.temporalGranularity).toBe('quarter');
    expect(map.get('en_month')?.temporalGranularity).toBe('month_of_year');
    expect(map.get('ar_month')?.temporalGranularity).toBe('month_of_year');

    expect(parseTemporalOrderKey('2026-W1', 'week')!).toBeLessThan(parseTemporalOrderKey('2026-W10', 'week')!);
    expect(parseTemporalOrderKey('يناير', 'month_of_year')!).toBeLessThan(parseTemporalOrderKey('ديسمبر', 'month_of_year')!);
    expect(parseTemporalOrderKey('Jan', 'month_of_year')!).toBe(1);
  });

  it('keeps unaliased aggregate calls (COUNT/MEDIAN) as measure and drives additivity from SQL', () => {
    const cols = [
      { name: 'COUNT(order_id)', typeName: 'bigint' },
      { name: 'MEDIAN(order_id)', typeName: 'decimal' },
      { name: 'weight_kg', typeName: 'decimal' },
      { name: 'shipment_count', typeName: 'bigint' },
      { name: 'unit_price', typeName: 'decimal' },
      { name: 'الوزن', typeName: 'decimal' }
    ];
    const rows = [
      { 'COUNT(order_id)': 5, 'MEDIAN(order_id)': 10, weight_kg: 120.5, shipment_count: 3, unit_price: 20, الوزن: 40 },
      { 'COUNT(order_id)': 9, 'MEDIAN(order_id)': 15, weight_kg: 210.0, shipment_count: 7, unit_price: 30, الوزن: 60 }
    ];
    const sql =
      'SELECT COUNT(order_id), MEDIAN(order_id), SUM(s.weight_kg) AS weight_kg, COUNT(DISTINCT s.shipment_id) AS shipment_count, AVG(p.unit_price) AS unit_price, SUM(الوزن) AS الوزن FROM s GROUP BY x';
    const classified = classifyColumns(cols, rows, sql, buildSemanticIndex(null));
    const map = new Map(classified.map(c => [c.name, c]));

    expect(map.get('COUNT(order_id)')?.role).toBe('measure');
    expect(map.get('COUNT(order_id)')?.sqlAggFn).toBe('COUNT');
    expect(map.get('COUNT(order_id)')?.isAdditiveMeasure).toBeTrue();
    expect(map.get('COUNT(order_id)')?.unit).toEqual({ kind: 'none' });

    expect(map.get('MEDIAN(order_id)')?.role).toBe('measure');
    expect(map.get('MEDIAN(order_id)')?.sqlAggFn).toBe('MEDIAN');
    expect(map.get('MEDIAN(order_id)')?.isAdditiveMeasure).toBeFalse();

    expect(map.get('weight_kg')?.sqlAggFn).toBe('SUM');
    expect(map.get('weight_kg')?.isAdditiveMeasure).toBeTrue();

    expect(map.get('shipment_count')?.sqlAggFn).toBe('COUNT_DISTINCT');
    expect(map.get('shipment_count')?.isAdditiveMeasure).toBeFalse();

    expect(map.get('unit_price')?.sqlAggFn).toBe('AVG');
    expect(map.get('unit_price')?.isAdditiveMeasure).toBeFalse();

    expect(map.get('الوزن')?.sqlAggFn).toBe('SUM');
    expect(map.get('الوزن')?.isAdditiveMeasure).toBeTrue();
  });

  it('checks outer-query only hasSqlAggregation (ignores WHERE subqueries, window functions, and literals)', () => {
    const subquerySql =
      'SELECT order_id, total_amount, ordered_at FROM orders WHERE ordered_at >= (SELECT MAX(ordered_at) FROM orders) LIMIT 50';
    expect(hasSqlAggregation(subquerySql, [{ isAggregateCall: false }])).toBeFalse();

    const windowSql =
      'SELECT order_id, SUM(amount) OVER (ORDER BY ordered_at) AS running_total, ordered_at FROM orders';
    expect(hasSqlAggregation(windowSql, [{ isAggregateCall: false }])).toBeFalse();

    const literalSql = "SELECT 'GROUP BY' AS label, order_id, total_amount FROM orders";
    expect(hasSqlAggregation(literalSql, [{ isAggregateCall: false }])).toBeFalse();

    const outerAggSql = 'SELECT COUNT(*) AS cnt FROM orders';
    expect(hasSqlAggregation(outerAggSql, [{ isAggregateCall: false }])).toBeTrue();

    const outerGroupSql = 'SELECT hub_code, COUNT(*) AS shipments FROM hubs GROUP BY hub_code';
    expect(hasSqlAggregation(outerGroupSql, [{ isAggregateCall: false }])).toBeTrue();
  });

  it('resolves semantic units conservatively and fails safe on complex SQL', () => {
    const retailIdx = buildSemanticIndex(RETAIL_SCHEMA);
    const revRes = classifyColumns(
      [{ name: 'city', typeName: 'varchar' }, { name: 'total_revenue', typeName: 'decimal' }],
      [{ city: 'Cairo', total_revenue: 1000 }, { city: 'Dubai', total_revenue: 2000 }],
      'SELECT c.city, SUM(o.total_amount) AS total_revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id GROUP BY c.city',
      retailIdx
    );
    expect(revRes[1].unit).toEqual({ kind: 'generic_currency' });

    const freightIdx = buildSemanticIndex(FREIGHT_SCHEMA);
    const egpRes = classifyColumns(
      [{ name: 'iso_code', typeName: 'varchar' }, { name: 'total_egp', typeName: 'decimal' }],
      [{ iso_code: 'EG', total_egp: 500 }, { iso_code: 'SA', total_egp: 900 }],
      'SELECT c.iso_code, SUM(i.amount) AS total_egp FROM invoices i JOIN countries c ON i.id = c.country_id GROUP BY c.iso_code',
      freightIdx
    );
    expect(egpRes[1].unit).toEqual({ kind: 'iso_currency', code: 'EGP' });

    // COUNT(total_amount) must NOT inherit currency unit
    const countAmt = classifyColumns(
      [{ name: 'city', typeName: 'varchar' }, { name: 'amt_count', typeName: 'bigint' }],
      [{ city: 'Cairo', amt_count: 3 }, { city: 'Dubai', amt_count: 4 }],
      'SELECT c.city, COUNT(o.total_amount) AS amt_count FROM orders o GROUP BY c.city',
      retailIdx
    );
    expect(countAmt[1].unit).toEqual({ kind: 'none' });

    // CASE / arithmetic / UNION / string literal 'FROM' fail safe to none
    for (const sql of [
      "SELECT c.city, CASE WHEN o.total_amount > 0 THEN 1 ELSE 0 END AS total_amount FROM orders o",
      'SELECT c.city, o.total_amount / 2 AS total_amount FROM orders o',
      'SELECT c.city, o.total_amount FROM orders o UNION SELECT c.city, o.total_amount FROM orders o',
      "SELECT 'FROM Cairo' AS city, total_amount FROM orders"
    ]) {
      const scan = extractSqlProjections(sanitizeSql(sql));
      if (sql.includes('UNION')) {
        expect(scan.projections.size).toBe(0);
      } else if (sql.includes('CASE') || sql.includes('/ 2')) {
        const res = classifyColumns(
          [{ name: 'city', typeName: 'varchar' }, { name: 'total_amount', typeName: 'decimal' }],
          [{ city: 'Cairo', total_amount: 10 }, { city: 'Dubai', total_amount: 20 }],
          sql,
          retailIdx
        );
        expect(res[1].unit).toEqual({ kind: 'none' });
      }
    }
  });

  it('splits percent heuristics cleanly into 0_to_1 vs 0_to_100 and ignores bare rate', () => {
    const cols = [
      { name: 'share', typeName: 'decimal' },
      { name: 'margin_pct', typeName: 'decimal' },
      { name: 'conversion_rate', typeName: 'decimal' }
    ];
    const rows = [
      { share: 0.15, margin_pct: 15, conversion_rate: 0.15 },
      { share: 0.35, margin_pct: 35, conversion_rate: 0.35 }
    ];
    const res = classifyColumns(cols, rows, '', buildSemanticIndex(null));
    expect(res[0].unit).toEqual({ kind: 'percent', scale: '0_to_1' });
    expect(res[1].unit).toEqual({ kind: 'percent', scale: '0_to_100' });
    expect(res[2].unit).toEqual({ kind: 'none' });
  });
});
