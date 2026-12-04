import { ComponentFixture, TestBed } from '@angular/core/testing';
import { DataTableComponent } from './data-table.component';
import { ColumnMeta } from '../../core/models/nabeh.models';

describe('DataTableComponent', () => {
  let component: DataTableComponent;
  let fixture: ComponentFixture<DataTableComponent>;

  const mockColumns: ColumnMeta[] = [
    { name: 'category', typeName: 'VARCHAR' },
    { name: 'amount', typeName: 'NUMERIC' },
    { name: 'created_at', typeName: 'TIMESTAMP' },
    { name: 'is_active', typeName: 'BOOLEAN' }
  ];

  const mockRows = [
    { category: 'Electronics', amount: 5000000, created_at: '2026-01-01', is_active: true },
    { category: 'Books', amount: 1200, created_at: '2026-01-02', is_active: false },
    { category: 'Furniture', amount: null, created_at: '2026-01-03', is_active: true }
  ];

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DataTableComponent]
    }).compileComponents();

    fixture = TestBed.createComponent(DataTableComponent);
    component = fixture.componentInstance;
    component.columns = mockColumns;
    component.rows = mockRows;
    fixture.detectChanges();
  });

  it('should create data table component', () => {
    expect(component).toBeTruthy();
  });

  it('should infer column type icons correctly', () => {
    expect(component.colTypeIcon(mockColumns[0])).toBe('Aa'); // Category
    expect(component.colTypeIcon(mockColumns[1])).toBe('$');  // Amount
    expect(component.colTypeIcon(mockColumns[2])).toBe('📅'); // created_at
    expect(component.colTypeIcon(mockColumns[3])).toBe('✓');  // is_active
  });

  it('should identify numeric columns', () => {
    expect(component.isNumeric(mockColumns[1])).toBeTrue();
    expect(component.isNumeric(mockColumns[0])).toBeFalse();
  });

  it('should display numeric values as returned from the database without comma formatting', () => {
    component.columns = [
      { name: 'category', typeName: 'VARCHAR' },
      { name: 'amount', typeName: 'NUMERIC' },
      { name: 'phone', typeName: 'VARCHAR' },
      { name: 'precision_val', typeName: 'DECIMAL' }
    ];
    component.rows = [
      { category: 'Electronics', amount: 5000000, phone: '01012345678', precision_val: 12.345678 },
      { category: 'Books', amount: 1200, phone: '+201012345678', precision_val: 0.00005 }
    ];
    fixture.detectChanges();

    const firstRowCells = Array.from(fixture.nativeElement.querySelectorAll('tbody tr:first-child td:not(.row-idx)'))
      .map((el: any) => el.textContent.trim());
    expect(firstRowCells).toEqual(['5000000', '01012345678', '12.345678']);

    const secondRowCells = Array.from(fixture.nativeElement.querySelectorAll('tbody tr:nth-child(2) td:not(.row-idx)'))
      .map((el: any) => el.textContent.trim());
    expect(secondRowCells).toEqual(['1200', '+201012345678', '0.00005']);
  });

  it('should detect null or undefined values', () => {
    expect(component.isNullValue(mockRows[2], 'amount')).toBeTrue();
    expect(component.isNullValue(mockRows[0], 'amount')).toBeFalse();
  });

  it('should filter rows based on filterQuery', () => {
    component.filterQuery = 'Books';
    expect(component.filteredRows.length).toBe(1);
    expect(component.filteredRows[0]['category']).toBe('Books');

    component.filterQuery = 'Electronics';
    expect(component.filteredRows.length).toBe(1);
    expect(component.filteredRows[0]['category']).toBe('Electronics');

    component.filterQuery = 'NonExistent';
    expect(component.filteredRows.length).toBe(0);
  });

  it('should sort rows correctly when toggleSort is called', () => {
    // Initial sort on amount (numeric) defaults to desc
    component.toggleSort(mockColumns[1]);
    expect(component.sortField).toBe('amount');
    expect(component.sortDir).toBe('desc');
    expect(component.sortedRows[0]['category']).toBe('Electronics');

    // Toggle again should switch to asc
    component.toggleSort(mockColumns[1]);
    expect(component.sortDir).toBe('asc');
    expect(component.sortedRows[0]['category']).toBe('Furniture'); // null is treated as lowest
  });

  it('should shift displayed row indices by startOffset', () => {
    component.startOffset = 100;
    fixture.detectChanges();

    const idxCells = Array.from(fixture.nativeElement.querySelectorAll('tbody td.row-idx'))
      .map((el: any) => el.textContent.trim());
    expect(idxCells).toEqual(['101', '102', '103']);
  });

  it('should preserve original row indices when filtering and sorting on an offset page', () => {
    component.startOffset = 1000;
    component.filterQuery = 'Furniture';
    fixture.detectChanges();

    const filteredIdx = Array.from(fixture.nativeElement.querySelectorAll('tbody td.row-idx'))
      .map((el: any) => el.textContent.trim());
    expect(filteredIdx).toEqual(['1003']);

    component.filterQuery = '';
    component.toggleSort(mockColumns[0]); // category asc: Books (#1002), Electronics (#1001), Furniture (#1003)
    fixture.detectChanges();

    const sortedIdx = Array.from(fixture.nativeElement.querySelectorAll('tbody td.row-idx'))
      .map((el: any) => el.textContent.trim());
    expect(sortedIdx).toEqual(['1002', '1001', '1003']);
  });

  it('should support uppercase row keys with memoized numeric, filter, and sort signals', () => {
    component.columns = [{ name: 'category', typeName: 'VARCHAR' }, { name: 'amount', typeName: 'NUMERIC' }];
    component.rows = [
      { CATEGORY: 'Alpha', AMOUNT: 200 },
      { CATEGORY: 'Beta', AMOUNT: 5000 }
    ];
    fixture.detectChanges();

    expect(component.isNumeric({ name: 'amount', typeName: 'NUMERIC' })).toBeTrue();
    component.filterQuery = 'beta';
    expect(component.filteredRows.length).toBe(1);
    component.filterQuery = '';
    component.toggleSort({ name: 'amount', typeName: 'NUMERIC' });
    expect(component.sortedRows[0]['CATEGORY']).toBe('Beta');
  });

  it('should enable virtual scroll only when rows exceed 100', () => {
    expect(component.useVirtualScroll).toBeFalse();
    component.rows = Array.from({ length: 101 }, (_, i) => ({
      category: `Cat ${i}`,
      amount: i * 10,
      created_at: '2026-01-01',
      is_active: true
    }));
    expect(component.useVirtualScroll).toBeTrue();
  });
});

