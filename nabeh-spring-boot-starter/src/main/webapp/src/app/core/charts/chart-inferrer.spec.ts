import { QueryResult, SanitizedSchemaResponse } from '../models/nabeh.models';
import { ALL_MEASURES_VALUE } from './chart.models';
import { inferChartSpec, toPrimeChartType } from './chart-inferrer';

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
        { name: 'category', type: 'varchar' },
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
        { name: 'total_amount', type: 'decimal', unit: 'currency' }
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

function makeResult(partial: Partial<QueryResult>): QueryResult {
  return {
    sql: '',
    columns: [],
    rows: [],
    rowCount: partial.rows?.length ?? 0,
    ...partial
  };
}

describe('chart-inferrer (§6.5 multi-schema golden matrix)', () => {
  it('1. 1x1 scalar returns null (G1)', () => {
    const res = makeResult({
      sql: 'SELECT SUM(o.total_amount) AS total_revenue FROM orders o',
      columns: [{ name: 'total_revenue', typeName: 'DECIMAL' }],
      rows: [{ total_revenue: 12000 }]
    });
    expect(inferChartSpec(res, RETAIL_SCHEMA)).toBeNull();
  });

  it('2. hub_code + COUNT(*) with 30 rows charts as R3 (NOT null) with and without schema', () => {
    const rows = Array.from({ length: 30 }, (_, i) => ({
      hub_code: `HUB-${String(i + 1).padStart(2, '0')}`,
      shipments: 100 - i
    }));
    const res = makeResult({
      sql: 'SELECT h.hub_code, COUNT(*) AS shipments FROM hubs h JOIN shipments s ON s.origin_hub_id = h.hub_id GROUP BY h.hub_code',
      columns: [{ name: 'hub_code', typeName: 'VARCHAR' }, { name: 'shipments', typeName: 'BIGINT' }],
      rows
    });
    for (const schema of [FREIGHT_SCHEMA, null]) {
      const spec = inferChartSpec(res, schema)!;
      expect(spec).not.toBeNull();
      expect(spec.dimensionCol?.name).toBe('hub_code');
      expect(spec.dimensionCol?.role).toBe('category');
      expect(spec.defaultType).toBe('horizontal-bar');
      expect(spec.confidence).toBe('medium');
      expect(spec.autoActivate).toBeFalse();
      expect(spec.notices).toContain(jasmine.objectContaining({
        code: 'CATEGORY_CAPPED',
        params: { shown: 25, total: 30 }
      }));
    }
  });

  it('3. iso_code + SUM(total_amount) charts as R3 with donut & autoActivate', () => {
    const res = makeResult({
      sql: 'SELECT c.iso_code, SUM(i.total_amount) AS gross FROM invoices i JOIN countries c ON i.country_id = c.country_id GROUP BY c.iso_code',
      columns: [{ name: 'iso_code', typeName: 'VARCHAR' }, { name: 'gross', typeName: 'DECIMAL' }],
      rows: [
        { iso_code: 'EG', gross: 500 },
        { iso_code: 'SA', gross: 800 },
        { iso_code: 'AE', gross: 650 }
      ]
    });
    for (const schema of [FREIGHT_SCHEMA, null]) {
      const spec = inferChartSpec(res, schema)!;
      expect(spec).not.toBeNull();
      expect(spec.dimensionCol?.role).toBe('category');
      expect(spec.defaultType).toBe('bar');
      expect(spec.allowedTypes).toContain('donut');
      expect(spec.autoActivate).toBeTrue();
    }
  });

  it('4. SUM(weight_kg) AS weight_kg is additive with schema=null and zero retail words', () => {
    const res = makeResult({
      sql: 'SELECT h.hub_code, SUM(s.weight_kg) AS weight_kg FROM shipments s JOIN hubs h ON s.hub_id = h.hub_id GROUP BY h.hub_code',
      columns: [{ name: 'hub_code', typeName: 'VARCHAR' }, { name: 'weight_kg', typeName: 'DECIMAL' }],
      rows: [
        { hub_code: 'CAI', weight_kg: 1200 },
        { hub_code: 'DXB', weight_kg: 2400 },
        { hub_code: 'JED', weight_kg: 1800 },
        { hub_code: 'AMM', weight_kg: 900 },
        { hub_code: 'DOH', weight_kg: 1500 }
      ]
    });
    const spec = inferChartSpec(res, null)!;
    expect(spec.activeMeasures[0].isAdditiveMeasure).toBeTrue();
    expect(spec.allowedTypes).toContain('donut');
    expect(spec.autoActivate).toBeTrue();
  });

  it('5. schema=null bare JDBC [city_name, shipment_count] charts as high-confidence R3', () => {
    const res = makeResult({
      sql: 'SELECT city_name, COUNT(*) AS shipment_count FROM deliveries GROUP BY city_name',
      columns: [{ name: 'city_name', typeName: 'VARCHAR' }, { name: 'shipment_count', typeName: 'BIGINT' }],
      rows: [
        { city_name: 'Cairo', shipment_count: 14 },
        { city_name: 'Alex', shipment_count: 22 },
        { city_name: 'Giza', shipment_count: 9 },
        { city_name: 'Tanta', shipment_count: 17 },
        { city_name: 'Aswan', shipment_count: 11 }
      ]
    });
    const spec = inferChartSpec(res, null)!;
    expect(spec.confidence).toBe('high');
    expect(spec.autoActivate).toBeTrue();
  });

  it('6. COUNT(DISTINCT s.shipment_id) is non-additive and excludes donut', () => {
    const res = makeResult({
      sql: 'SELECT h.hub_name, COUNT(DISTINCT s.shipment_id) AS shipment_count FROM hubs h JOIN shipment_legs l ON h.hub_id = l.hub_id JOIN shipments s ON l.shipment_id = s.shipment_id GROUP BY h.hub_name ORDER BY shipment_count DESC',
      columns: [{ name: 'hub_name', typeName: 'VARCHAR' }, { name: 'shipment_count', typeName: 'BIGINT' }],
      rows: [
        { hub_name: 'Cairo', shipment_count: 45 },
        { hub_name: 'Alex', shipment_count: 30 },
        { hub_name: 'Jeddah', shipment_count: 25 },
        { hub_name: 'Dubai', shipment_count: 20 }
      ]
    });
    const spec = inferChartSpec(res, FREIGHT_SCHEMA)!;
    expect(spec.defaultType).toBe('horizontal-bar');
    expect(spec.allowedTypes).toEqual(['bar', 'horizontal-bar']);
    expect(spec.allowedTypes).not.toContain('donut');
    expect(spec.autoActivate).toBeTrue();
  });

  it('7. annual depreciation by period_year (3 rows) is R1a bar (chronological temporal)', () => {
    const res = makeResult({
      sql: 'SELECT period_year, SUM(amount) AS total_dep FROM asset_depreciation GROUP BY period_year',
      columns: [{ name: 'period_year', typeName: 'INT' }, { name: 'total_dep', typeName: 'DECIMAL' }],
      rows: [
        { period_year: 2024, total_dep: 10000 },
        { period_year: 2025, total_dep: 12000 },
        { period_year: 2026, total_dep: 15000 }
      ]
    });
    const spec = inferChartSpec(res, FREIGHT_SCHEMA)!;
    expect(spec.dimensionCol?.role).toBe('temporal');
    expect(spec.dimensionCol?.temporalGranularity).toBe('year');
    expect(spec.defaultType).toBe('bar');
    expect(spec.allowedTypes).toEqual(['line', 'area', 'bar']);
    expect(spec.autoActivate).toBeTrue();
  });

  it('8. raw fuel_logs listing hits G3 -> null', () => {
    const res = makeResult({
      sql: 'SELECT fuel_log_id, vehicle_id, liters, logged_on FROM fuel_logs LIMIT 50',
      columns: [
        { name: 'fuel_log_id', typeName: 'INT' },
        { name: 'vehicle_id', typeName: 'INT' },
        { name: 'liters', typeName: 'DECIMAL' },
        { name: 'logged_on', typeName: 'DATE' }
      ],
      rows: [
        { fuel_log_id: 1, vehicle_id: 10, liters: 50, logged_on: '2026-01-01' },
        { fuel_log_id: 2, vehicle_id: 11, liters: 60, logged_on: '2026-01-02' }
      ]
    });
    expect(inferChartSpec(res, FREIGHT_SCHEMA)).toBeNull();
    expect(inferChartSpec(res, null)).toBeNull();
  });

  it('9. retail revenue by city (ranked desc) is R3 horizontal-bar with generic_currency and donut', () => {
    const res = makeResult({
      sql: 'SELECT c.city, SUM(o.total_amount) AS total_revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id GROUP BY c.city ORDER BY total_revenue DESC',
      columns: [{ name: 'city', typeName: 'VARCHAR' }, { name: 'total_revenue', typeName: 'DECIMAL' }],
      rows: [
        { city: 'Cairo', total_revenue: 9000 },
        { city: 'Dubai', total_revenue: 7000 },
        { city: 'Riyadh', total_revenue: 5000 },
        { city: 'Alexandria', total_revenue: 3000 }
      ]
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.defaultType).toBe('horizontal-bar');
    expect(spec.activeMeasures[0].unit).toEqual({ kind: 'generic_currency' });
    expect(spec.allowedTypes).toContain('donut');
    expect(spec.autoActivate).toBeTrue();
  });

  it('10. descending monthly time series emits CHRONOLOGICAL_SORT and defaults to line', () => {
    const rows = Array.from({ length: 12 }, (_, i) => ({
      month: `2026-${String(12 - i).padStart(2, '0')}`,
      revenue: 1000 + i * 50
    }));
    const res = makeResult({
      sql: 'SELECT month, SUM(total_amount) AS revenue FROM orders GROUP BY month ORDER BY month DESC',
      columns: [{ name: 'month', typeName: 'VARCHAR' }, { name: 'revenue', typeName: 'DECIMAL' }],
      rows
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.defaultType).toBe('line');
    expect(spec.chronologicallySorted).toBeTrue();
    expect(spec.notices).toContain(jasmine.objectContaining({ code: 'CHRONOLOGICAL_SORT' }));
    expect(spec.autoActivate).toBeTrue();
  });

  it('11. R2 revenue by city and status offers grouped bar and stacked-bar', () => {
    const cities = ['Cairo', 'Alex', 'Riyadh', 'Dubai'];
    const statuses = ['COMPLETED', 'PENDING', 'CANCELLED'];
    const rows = cities.flatMap(city =>
      statuses.map((status, idx) => ({ city, status, revenue: 100 * (idx + 1) }))
    );
    const res = makeResult({
      sql: 'SELECT c.city, o.status, SUM(o.total_amount) AS revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id GROUP BY c.city, o.status',
      columns: [
        { name: 'city', typeName: 'VARCHAR' },
        { name: 'status', typeName: 'VARCHAR' },
        { name: 'revenue', typeName: 'DECIMAL' }
      ],
      rows
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.dimensionCol?.name).toBe('city');
    expect(spec.seriesPivotCol?.name).toBe('status');
    expect(spec.allowedTypes).toContain('stacked-bar');
    expect(spec.autoActivate).toBeTrue();
  });

  it('12. incompatible multi-measure prefers SUM/unit over COUNT and hides All metrics', () => {
    const res = makeResult({
      sql: 'SELECT p.category, COUNT(*) AS order_count, SUM(o.total_amount) AS revenue FROM orders o JOIN products p ON o.id = p.product_id GROUP BY p.category',
      columns: [
        { name: 'category', typeName: 'VARCHAR' },
        { name: 'order_count', typeName: 'BIGINT' },
        { name: 'revenue', typeName: 'DECIMAL' }
      ],
      rows: [
        { category: 'Electronics', order_count: 15, revenue: 50000 },
        { category: 'Home', order_count: 12, revenue: 32000 },
        { category: 'Accessories', order_count: 40, revenue: 18000 }
      ]
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.scaleCompatibleAll).toBeFalse();
    expect(spec.activeMeasures.map(m => m.name)).toEqual(['revenue']);
    expect(spec.candidateMeasures.map(m => m.name)).toEqual(['revenue', 'order_count']);
    expect(spec.autoActivate).toBeTrue();

    // Schema-less tie-break: SUM(weight_kg) beats COUNT(*) even without retail words
    const freightRes = makeResult({
      sql: 'SELECT hub_code, COUNT(*) AS shipment_count, SUM(weight_kg) AS weight_kg FROM s GROUP BY hub_code',
      columns: [
        { name: 'hub_code', typeName: 'VARCHAR' },
        { name: 'shipment_count', typeName: 'BIGINT' },
        { name: 'weight_kg', typeName: 'DECIMAL' }
      ],
      rows: [
        { hub_code: 'CAI', shipment_count: 10, weight_kg: 1200.5 },
        { hub_code: 'DXB', shipment_count: 25, weight_kg: 3400.2 }
      ]
    });
    const freightSpec = inferChartSpec(freightRes, null)!;
    expect(freightSpec.activeMeasures[0].name).toBe('weight_kg');
  });

  it('13. AVG(unit_price) excludes donut and R3 multi-measure never offers stacked-bar', () => {
    const avgRes = makeResult({
      sql: 'SELECT p.category, AVG(p.unit_price) AS avg_price FROM products p GROUP BY p.category',
      columns: [{ name: 'category', typeName: 'VARCHAR' }, { name: 'avg_price', typeName: 'DECIMAL' }],
      rows: [
        { category: 'A', avg_price: 50 },
        { category: 'B', avg_price: 80 },
        { category: 'C', avg_price: 60 }
      ]
    });
    const avgSpec = inferChartSpec(avgRes, RETAIL_SCHEMA)!;
    expect(avgSpec.allowedTypes).not.toContain('donut');

    const multiRes = makeResult({
      sql: 'SELECT category, SUM(a) AS m1, SUM(b) AS m2 FROM t GROUP BY category',
      columns: [
        { name: 'category', typeName: 'VARCHAR' },
        { name: 'm1', typeName: 'DECIMAL' },
        { name: 'm2', typeName: 'DECIMAL' }
      ],
      rows: [
        { category: 'A', m1: 100, m2: 120 },
        { category: 'B', m1: 150, m2: 140 },
        { category: 'C', m1: 90, m2: 110 }
      ]
    });
    const multiSpec = inferChartSpec(multiRes, null)!;
    expect(multiSpec.scaleCompatibleAll).toBeTrue();
    expect(multiSpec.activeMeasures.length).toBe(2);
    expect(multiSpec.allowedTypes).not.toContain('stacked-bar');
    expect(multiSpec.allowedTypes).not.toContain('donut');

    // Focusing one metric via pinnedMeasure recomputes donut eligibility
    const focused = inferChartSpec(multiRes, null, { pinnedMeasure: 'm1' })!;
    expect(focused.activeMeasures.map(m => m.name)).toEqual(['m1']);
    expect(focused.allowedTypes).toContain('donut');

    const all = inferChartSpec(multiRes, null, { pinnedMeasure: ALL_MEASURES_VALUE })!;
    expect(all.activeMeasures.length).toBe(2);
  });

  it('14. sku + product_name + revenue sets unplottedCols=1 (medium) and supports dimension switching', () => {
    const res = makeResult({
      sql: 'SELECT sku, product_name, SUM(amount) AS revenue FROM s GROUP BY sku, product_name LIMIT 10',
      columns: [
        { name: 'sku', typeName: 'VARCHAR' },
        { name: 'product_name', typeName: 'VARCHAR' },
        { name: 'revenue', typeName: 'DECIMAL' }
      ],
      rows: [
        { sku: 'EL-1', product_name: 'Headphones', revenue: 500 },
        { sku: 'HM-2', product_name: 'Espresso', revenue: 300 }
      ]
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.confidence).toBe('medium');
    expect(spec.autoActivate).toBeFalse();
    expect(spec.candidateDimensions.map(d => d.name)).toEqual(['sku', 'product_name']);

    const switched = inferChartSpec(res, RETAIL_SCHEMA, { pinnedDimension: 'product_name' })!;
    expect(switched.dimensionCol?.name).toBe('product_name');
  });

  it('15. 5-col orders listing AND 3-col latest orders (even with WHERE MAX subquery) hit G3 -> null', () => {
    const fiveCol = makeResult({
      sql: 'SELECT order_id, customer_id, status, total_amount, ordered_at FROM orders LIMIT 50',
      columns: [
        { name: 'order_id', typeName: 'INT' },
        { name: 'customer_id', typeName: 'INT' },
        { name: 'status', typeName: 'VARCHAR' },
        { name: 'total_amount', typeName: 'DECIMAL' },
        { name: 'ordered_at', typeName: 'DATETIME' }
      ],
      rows: [
        { order_id: 1, customer_id: 10, status: 'PAID', total_amount: 100, ordered_at: '2026-01-01T10:00:00' },
        { order_id: 2, customer_id: 11, status: 'PAID', total_amount: 200, ordered_at: '2026-01-02T10:00:00' }
      ]
    });
    expect(inferChartSpec(fiveCol, RETAIL_SCHEMA)).toBeNull();

    const threeCol = makeResult({
      sql: 'SELECT order_id, total_amount, ordered_at FROM orders WHERE ordered_at >= (SELECT MAX(ordered_at) FROM orders) ORDER BY ordered_at DESC LIMIT 50',
      columns: [
        { name: 'order_id', typeName: 'INT' },
        { name: 'total_amount', typeName: 'DECIMAL' },
        { name: 'ordered_at', typeName: 'DATETIME' }
      ],
      rows: [
        { order_id: 1, total_amount: 100, ordered_at: '2026-01-01T10:00:00' },
        { order_id: 2, total_amount: 200, ordered_at: '2026-01-02T10:00:00' }
      ]
    });
    expect(inferChartSpec(threeCol, RETAIL_SCHEMA)).toBeNull();
  });

  it('16. GROUP BY customer_id, status does NOT promote customer_id -> Stop Gate -> null', () => {
    const res = makeResult({
      sql: 'SELECT customer_id, status, SUM(amount) AS amount FROM orders GROUP BY customer_id, status',
      columns: [
        { name: 'customer_id', typeName: 'INT' },
        { name: 'status', typeName: 'VARCHAR' },
        { name: 'amount', typeName: 'DECIMAL' }
      ],
      rows: [
        { customer_id: 1, status: 'PAID', amount: 100 },
        { customer_id: 1, status: 'OPEN', amount: 50 },
        { customer_id: 2, status: 'PAID', amount: 200 },
        { customer_id: 2, status: 'OPEN', amount: 75 },
        { customer_id: 3, status: 'PAID', amount: 300 },
        { customer_id: 3, status: 'OPEN', amount: 80 },
        { customer_id: 4, status: 'PAID', amount: 400 },
        { customer_id: 4, status: 'OPEN', amount: 90 }
      ]
    });
    // status has 2 values, customer_id is an identifier (NOT a category), so R2 does not match and Stop Gate returns null
    expect(inferChartSpec(res, RETAIL_SCHEMA)).toBeNull();
  });

  it('17. sole non-measure unique identifier on aggregated query promotes to category (30 hubs -> R3)', () => {
    const rows = Array.from({ length: 30 }, (_, i) => ({
      origin_hub_id: i + 1,
      shipments: 50 - i
    }));
    const res = makeResult({
      sql: 'SELECT origin_hub_id, COUNT(*) AS shipments FROM shipments GROUP BY origin_hub_id',
      columns: [{ name: 'origin_hub_id', typeName: 'INT' }, { name: 'shipments', typeName: 'BIGINT' }],
      rows
    });
    const spec = inferChartSpec(res, FREIGHT_SCHEMA)!;
    expect(spec).not.toBeNull();
    expect(spec.dimensionCol?.role).toBe('category');
    expect(spec.defaultType).toBe('horizontal-bar');
    expect(spec.notices).toContain(jasmine.objectContaining({
      code: 'CATEGORY_CAPPED',
      params: { shown: 25, total: 30 }
    }));
  });

  it('18. time series >200 points emits TIME_POINTS_CAPPED (latest 200) and duplicate categories hit Stop Gate', () => {
    const rows = Array.from({ length: 250 }, (_, i) => {
      const d = new Date(Date.UTC(2025, 0, 1 + i)).toISOString().slice(0, 10);
      return { day: d, amount: i + 10 };
    });
    const tsRes = makeResult({
      sql: 'SELECT day, SUM(amount) AS amount FROM t GROUP BY day',
      columns: [{ name: 'day', typeName: 'DATE' }, { name: 'amount', typeName: 'DECIMAL' }],
      rows
    });
    const tsSpec = inferChartSpec(tsRes, null)!;
    expect(tsSpec.maxPlottedItems).toBe(200);
    expect(tsSpec.autoActivate).toBeFalse();
    expect(tsSpec.notices).toContain(jasmine.objectContaining({
      code: 'TIME_POINTS_CAPPED',
      params: { shown: 200, total: 250 }
    }));

    const dupRes = makeResult({
      sql: 'SELECT city, metric FROM t',
      columns: [{ name: 'city', typeName: 'VARCHAR' }, { name: 'metric', typeName: 'DECIMAL' }],
      rows: [
        { city: 'Cairo', metric: 10 },
        { city: 'Cairo', metric: 20 },
        { city: 'Alex', metric: 30 }
      ]
    });
    expect(inferChartSpec(dupRes, null)).toBeNull();
  });

  it('19. R4 top-10 largest orders charts with explicitRowLimit=true -> high autoActivate', () => {
    const rows = Array.from({ length: 10 }, (_, i) => ({
      order_id: 100 + i,
      total_amount: 1000 - i * 50
    }));
    const res = makeResult({
      sql: 'SELECT order_id, total_amount FROM orders ORDER BY total_amount DESC LIMIT 10',
      columns: [{ name: 'order_id', typeName: 'INT' }, { name: 'total_amount', typeName: 'DECIMAL' }],
      rows,
      pagination: {
        offset: 0, limit: 10, page: 1, hasMore: false, continuation: false,
        explicitRowLimit: true, capReached: false, reportRecommended: false
      }
    });
    const spec = inferChartSpec(res, RETAIL_SCHEMA)!;
    expect(spec.defaultType).toBe('horizontal-bar');
    expect(spec.confidence).toBe('high');
    expect(spec.autoActivate).toBeTrue();
  });

  it('20. Arabic-aliased SQL (schema=null) charts with additive SUM', () => {
    const res = makeResult({
      sql: 'SELECT الدولة, SUM(الوزن) AS الوزن FROM الشحنات GROUP BY الدولة',
      columns: [{ name: 'الدولة', typeName: 'VARCHAR' }, { name: 'الوزن', typeName: 'DECIMAL' }],
      rows: [
        { الدولة: 'مصر', الوزن: 500 },
        { الدولة: 'السعودية', الوزن: 900 },
        { الدولة: 'الإمارات', الوزن: 700 },
        { الدولة: 'الأردن', الوزن: 300 }
      ]
    });
    const spec = inferChartSpec(res, null)!;
    expect(spec.dimensionCol?.role).toBe('category');
    expect(spec.activeMeasures[0].sqlAggFn).toBe('SUM');
    expect(spec.activeMeasures[0].isAdditiveMeasure).toBeTrue();
    expect(spec.allowedTypes).toContain('donut');
    expect(spec.autoActivate).toBeTrue();
  });

  it('21. partial detection: active pagination beats STORED_PREVIEW and non-sticky previewTruncated clears', () => {
    const baseCols = [{ name: 'city', typeName: 'VARCHAR' }, { name: 'cnt', typeName: 'BIGINT' }];
    const rows = [
      { city: 'Cairo', cnt: 10 },
      { city: 'Alex', cnt: 20 }
    ];
    const pagedHistory = makeResult({
      sql: 'SELECT city, COUNT(*) AS cnt FROM t GROUP BY city',
      columns: baseCols,
      rows,
      totalRowCount: 5,
      pagination: {
        offset: 2, limit: 2, page: 2, hasMore: true, continuation: false,
        explicitRowLimit: false, capReached: false, reportRecommended: false
      }
    });
    const pagedSpec = inferChartSpec(pagedHistory, null, { fromHistory: true, previewTruncated: true })!;
    expect(pagedSpec.autoActivate).toBeFalse();
    expect(pagedSpec.notices[0]).toEqual({
      code: 'PARTIAL_WITH_TOTAL',
      params: { start: 3, end: 4, total: 5 }
    });

    // Once all rows are loaded, stale previewTruncated does NOT stay sticky
    const loadedAll = makeResult({
      sql: 'SELECT city, COUNT(*) AS cnt FROM t GROUP BY city',
      columns: baseCols,
      rows,
      totalRowCount: 2,
      rowCount: 2,
      pagination: {
        offset: 0, limit: 2, page: 1, hasMore: false, continuation: false,
        explicitRowLimit: false, capReached: false, reportRecommended: false
      }
    });
    const fullSpec = inferChartSpec(loadedAll, null, { fromHistory: true, previewTruncated: true })!;
    expect(fullSpec.autoActivate).toBeTrue();
    expect(fullSpec.notices).toEqual([]);
  });

  it('22. maps all ChartTypes to PrimeChartType and handles R5 scatter', () => {
    expect(toPrimeChartType('bar')).toBe('bar');
    expect(toPrimeChartType('horizontal-bar')).toBe('bar');
    expect(toPrimeChartType('stacked-bar')).toBe('bar');
    expect(toPrimeChartType('line')).toBe('line');
    expect(toPrimeChartType('area')).toBe('line');
    expect(toPrimeChartType('donut')).toBe('doughnut');
    expect(toPrimeChartType('scatter')).toBe('scatter');

    const scatterRes = makeResult({
      sql: 'SELECT x_val, y_val FROM measurements',
      columns: [{ name: 'x_val', typeName: 'DOUBLE' }, { name: 'y_val', typeName: 'DOUBLE' }],
      rows: [
        { x_val: 1, y_val: 10 },
        { x_val: 2, y_val: 25 },
        { x_val: 3, y_val: 40 }
      ]
    });
    const spec = inferChartSpec(scatterRes, null)!;
    expect(spec.defaultType).toBe('scatter');
    expect(spec.confidence).toBe('medium');
    expect(spec.autoActivate).toBeFalse();
  });
});
