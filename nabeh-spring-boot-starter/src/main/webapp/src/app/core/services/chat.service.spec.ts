import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideTransloco, TranslocoService } from '@jsverse/transloco';
import { provideTranslocoMessageformat } from '@jsverse/transloco-messageformat';
import { selectPageSummaryKey } from './page-summary';
import { ChatService } from './chat.service';
import { LayoutService } from './layout.service';
import { ApiService } from './api.service';

interface PageSummaryCase {
  name: string;
  offset: number;
  returnedCount: number;
  totalRowCount: number | null;
  hasMore: boolean;
  capReached: boolean;
  reportRecommended: boolean;
  scalarAggregate: boolean;
  expectedKey: string;
}

describe('page-summary normative fixture and ChatService merge', () => {
  it('matches all cases from shared page-summary-cases.json', async () => {
    const res = await fetch('/i18n/page-summary-cases.json');
    expect(res.ok).toBeTrue();
    const cases: PageSummaryCase[] = await res.json();
    expect(cases.length).toBeGreaterThanOrEqual(12);

    for (const c of cases) {
      const actual = selectPageSummaryKey(
        c.offset,
        c.returnedCount,
        c.hasMore,
        c.capReached,
        c.reportRecommended,
        c.totalRowCount !== null,
        c.scalarAggregate
      );
      expect(actual).withContext(c.name).toBe(c.expectedKey);
    }
  });

  it('reformats deterministic continuation summary via Transloco on loadPage and leaves non-deterministic answers alone', async () => {
    const arCatalog = await (await fetch('/i18n/ar.json')).json();
    const enCatalog = await (await fetch('/i18n/en.json')).json();

    await TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTransloco({
          config: { availableLangs: ['en', 'ar'], defaultLang: 'en', fallbackLang: 'en' }
        }),
        provideTranslocoMessageformat()
      ]
    }).compileComponents();

    const transloco = TestBed.inject(TranslocoService);
    transloco.setTranslation(enCatalog, 'en');
    transloco.setTranslation(arCatalog, 'ar');

    const service = TestBed.inject(ChatService);
    const layout = TestBed.inject(LayoutService);
    const api = TestBed.inject(ApiService);
    const httpMock = TestBed.inject(HttpTestingController);
    layout.applyLocale('ar', { persist: false });

    service.messages.set([
      {
        id: 'm-det',
        role: 'assistant',
        timestamp: new Date(),
        result: {
          sql: 'SELECT id FROM t',
          answer: 'عرض الصفوف 1–2 (توجد نتائج إضافية).',
          language: 'ar',
          columns: [{ name: 'id' }],
          rows: [{ id: 1 }, { id: 2 }],
          rowCount: 2,
          totalRowCount: 4,
          pagination: {
            offset: 0,
            limit: 2,
            page: 1,
            hasMore: true,
            nextCursor: 'next-1',
            prevCursor: null,
            continuation: true,
            explicitRowLimit: false,
            capReached: false,
            reportRecommended: false,
            deterministicSummary: true,
            maxOffset: 100
          }
        }
      },
      {
        id: 'm-legacy',
        role: 'assistant',
        timestamp: new Date(),
        result: {
          sql: 'SELECT id FROM t',
          answer: 'Custom LLM summary',
          language: 'en',
          columns: [{ name: 'id' }],
          rows: [{ id: 1 }, { id: 2 }],
          rowCount: 2,
          totalRowCount: 4,
          pagination: {
            offset: 0,
            limit: 2,
            page: 1,
            hasMore: true,
            nextCursor: 'next-legacy',
            prevCursor: null,
            continuation: true,
            explicitRowLimit: false,
            capReached: false,
            reportRecommended: false
          }
        }
      }
    ]);

    const p1 = service.loadPage('m-det', 'next-1', true);
    const req1 = httpMock.expectOne(api.askPageUrl);
    req1.flush({
      sql: 'SELECT id FROM t',
      columns: [{ name: 'id' }],
      rows: [{ id: 3 }, { id: 4 }],
      rowCount: 2,
      totalRowCount: 4,
      pagination: {
        offset: 2,
        limit: 2,
        page: 2,
        hasMore: false,
        nextCursor: null,
        prevCursor: 'prev-1',
        continuation: true,
        explicitRowLimit: false,
        capReached: false,
        reportRecommended: false,
        deterministicSummary: true,
        maxOffset: 100
      }
    });
    await p1;

    const mergedDet = service.messages().find(m => m.id === 'm-det')!;
    expect(mergedDet.result?.answer).toContain('4');
    expect(mergedDet.result?.answer).not.toContain('٤');

    const p2 = service.loadPage('m-legacy', 'next-legacy', true);
    const req2 = httpMock.expectOne(api.askPageUrl);
    req2.flush({
      sql: 'SELECT id FROM t',
      columns: [{ name: 'id' }],
      rows: [{ id: 3 }, { id: 4 }],
      rowCount: 2,
      totalRowCount: 4,
      pagination: {
        offset: 2,
        limit: 2,
        page: 2,
        hasMore: false,
        nextCursor: null,
        prevCursor: 'prev-2',
        continuation: true,
        explicitRowLimit: false,
        capReached: false,
        reportRecommended: false
      }
    });
    await p2;

    const mergedLegacy = service.messages().find(m => m.id === 'm-legacy')!;
    expect(mergedLegacy.result?.answer).toBe('Custom LLM summary');
    httpMock.verify();
  });
});
