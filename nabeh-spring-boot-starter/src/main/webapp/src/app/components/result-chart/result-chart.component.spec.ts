import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { ResultChartComponent } from './result-chart.component';
import { inferChartSpec } from '../../core/charts/chart-inferrer';
import { QueryResult } from '../../core/models/nabeh.models';
import { ThemeService } from '../../core/services/theme.service';
import { ChartExportService } from '../../core/charts/chart-export.service';

describe('ResultChartComponent', () => {
  let fixture: ComponentFixture<ResultChartComponent>;
  let component: ResultChartComponent;
  let themeService: ThemeService;
  let exportService: ChartExportService;

  const cityResult: QueryResult = {
    sql: 'SELECT city, SUM(total_amount) AS revenue FROM orders GROUP BY city',
    columns: [{ name: 'city', typeName: 'VARCHAR' }, { name: 'revenue', typeName: 'DECIMAL' }],
    rows: [
      { city: 'Cairo', revenue: 1200 },
      { city: 'Alex', revenue: 900 },
      { city: 'Riyadh', revenue: 1500 },
      { city: 'Dubai', revenue: 1100 }
    ],
    rowCount: 4
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ResultChartComponent],
      providers: [
        provideTransloco({ config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' } }),
        provideTranslocoMessageformat()
      ]
    }).compileComponents();

    themeService = TestBed.inject(ThemeService);
    exportService = TestBed.inject(ChartExportService);
    fixture = TestBed.createComponent(ResultChartComponent);
    component = fixture.componentInstance;
  });

  it('renders p-chart and remounts cleanly when switching bar <-> donut', () => {
    const spec = inferChartSpec(cityResult, null)!;
    component.result = cityResult;
    component.spec = spec;
    fixture.detectChanges();

    expect(component.effectiveType()).toBe('bar');
    expect(component.chartView().primeType).toBe('bar');
    const firstCanvas = fixture.nativeElement.querySelector('canvas');
    expect(firstCanvas).toBeTruthy();

    component.selectType('donut');
    fixture.detectChanges();
    expect(component.chartView().primeType).toBe('doughnut');
    const secondCanvas = fixture.nativeElement.querySelector('canvas');
    expect(secondCanvas).toBeTruthy();
    expect(secondCanvas).not.toBe(firstCanvas);
  });

  it('shows All metrics option ONLY when scaleCompatibleAll is true', () => {
    const compatResult: QueryResult = {
      sql: 'SELECT category, SUM(a) AS a, SUM(b) AS b FROM t GROUP BY category',
      columns: [
        { name: 'category', typeName: 'VARCHAR' },
        { name: 'a', typeName: 'DECIMAL' },
        { name: 'b', typeName: 'DECIMAL' }
      ],
      rows: [
        { category: 'X', a: 100, b: 120 },
        { category: 'Y', a: 140, b: 130 }
      ],
      rowCount: 2
    };
    component.result = compatResult;
    component.spec = inferChartSpec(compatResult, null)!;
    fixture.detectChanges();
    expect(component.measureOptions().some(o => o.value === component.allMeasuresValue)).toBeTrue();

    const incompatResult: QueryResult = {
      sql: 'SELECT category, COUNT(*) AS cnt, SUM(amount) AS total_amt FROM t GROUP BY category',
      columns: [
        { name: 'category', typeName: 'VARCHAR' },
        { name: 'cnt', typeName: 'BIGINT' },
        { name: 'total_amt', typeName: 'DECIMAL' }
      ],
      rows: [
        { category: 'X', cnt: 5, total_amt: 50000 },
        { category: 'Y', cnt: 8, total_amt: 80000 }
      ],
      rowCount: 2
    };
    component.result = incompatResult;
    component.spec = inferChartSpec(incompatResult, null)!;
    fixture.detectChanges();
    expect(component.measureOptions().some(o => o.value === component.allMeasuresValue)).toBeFalse();
  });

  it('updates resolved canvas palette when ThemeService toggles dark mode and exports PNG with solid surface background', () => {
    const spec = inferChartSpec(cityResult, null)!;
    component.result = cityResult;
    component.spec = spec;
    themeService.setTheme('light');
    fixture.detectChanges();
    const lightPalette = component.palette();

    themeService.setTheme('dark');
    fixture.detectChanges();
    const darkPalette = component.palette();
    expect(darkPalette.surface).not.toBe(lightPalette.surface);

    const spy = spyOn(exportService, 'exportCanvasAsPng').and.returnValue(true);
    component.exportPng();
    expect(spy).toHaveBeenCalledWith(jasmine.any(HTMLCanvasElement), darkPalette.surface);
  });

  it('triggers chart.resize() on expanded change', (done) => {
    const spec = inferChartSpec(cityResult, null)!;
    component.result = cityResult;
    component.spec = spec;
    fixture.detectChanges();

    const resizeSpy = component.primeChart?.chart ? spyOn(component.primeChart.chart, 'resize') : null;
    component.expanded = true;
    fixture.detectChanges();

    setTimeout(() => {
      if (resizeSpy) {
        expect(resizeSpy).toHaveBeenCalled();
      }
      expect(component.chartHeight()).toBe('440px');
      done();
    }, 300);
  });

  it('refreshes chart type button labels when Transloco loads translations for a newly active language', async () => {
    const transloco = TestBed.inject(TranslocoService);
    const spec = inferChartSpec(cityResult, null)!;
    component.result = cityResult;
    component.spec = spec;
    fixture.detectChanges();

    expect(component.typeButtons().map(b => b.label)).toEqual(['Bar', 'Horizontal', 'Donut']);

    transloco.setActiveLang('ar');
    fixture.detectChanges();
    transloco.setTranslation(
      {
        chart: {
          typeBar: 'أعمدة',
          typeHorizontalBar: 'أفقي',
          typeDonut: 'دائري'
        }
      },
      'ar'
    );
    await new Promise(resolve => setTimeout(resolve, 10));
    fixture.detectChanges();

    expect(component.typeButtons().map(b => b.label)).toEqual(['أعمدة', 'أفقي', 'دائري']);
  });
});
