import { Component, EventEmitter, Output, computed, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe } from '@jsverse/transloco';
import { ButtonModule } from 'primeng/button';
import { IconFieldModule } from 'primeng/iconfield';
import { InputIconModule } from 'primeng/inputicon';
import { InputTextModule } from 'primeng/inputtext';
import { TableModule } from 'primeng/table';
import { SchemaService } from '../../core/services/schema.service';
import { SanitizedTableDto } from '../../core/models/nabeh.models';

interface RelationshipNode {
  name: string;
  x: number;
  width: number;
  current: boolean;
}

interface RelationshipDiagram {
  width: number;
  label: string;
  nodes: RelationshipNode[];
  links: { x1: number; x2: number }[];
}

@Component({
  selector: 'app-catalog',
  standalone: true,
  imports: [CommonModule, FormsModule, ButtonModule, IconFieldModule, InputIconModule, InputTextModule, TableModule, TranslocoPipe],
  templateUrl: './catalog.component.html',
  styleUrls: ['./catalog.component.scss']
})
export class CatalogComponent {
  readonly schemaService = inject(SchemaService);
  @Output() askAbout = new EventEmitter<string>();

  readonly selected = computed(() => {
    const tables = this.schemaService.filteredTables();
    const name = this.schemaService.selectedTableName();
    return tables.find(table => table.name === name) ?? tables[0] ?? null;
  });

  choose(table: SanitizedTableDto): void {
    this.schemaService.selectTable(table.name);
  }

  ask(table: SanitizedTableDto): void {
    this.askAbout.emit(`Show the latest 10 ${table.name}`);
  }

  joinLabel(join: unknown): string {
    if (typeof join === 'string') return join;
    if (join && typeof join === 'object') {
      const record = join as Record<string, unknown>;
      const target = record['target'] ?? record['table'] ?? record['to'] ?? record['rightTable'];
      if (target) return String(target);
    }
    return '';
  }

  /** Current table in the middle, related tables on either side, as in the catalog wireframe. */
  relationshipDiagram(table: SanitizedTableDto): RelationshipDiagram | null {
    const targets: string[] = [];
    const seen = new Set<string>();
    for (const join of table.joins ?? []) {
      const label = this.joinLabel(join);
      if (!label || label === table.name || seen.has(label)) continue;
      seen.add(label);
      targets.push(label);
    }
    if (!targets.length) return null;

    const names = [...targets];
    const currentIndex = Math.floor(names.length / 2);
    names.splice(currentIndex, 0, table.name);

    const gap = 90;
    const pad = 10;
    let x = pad;
    const nodes: RelationshipNode[] = names.map((name, index) => {
      const width = Math.max(120, Math.ceil(name.length * 7.8) + 28);
      const node = { name, x, width, current: index === currentIndex };
      x += width + gap;
      return node;
    });
    const links = nodes.slice(0, -1).map((node, index) => ({
      x1: node.x + node.width,
      x2: nodes[index + 1].x
    }));
    return {
      width: x - gap + pad,
      label: this.relationshipLabel(table.name, targets),
      nodes,
      links
    };
  }

  private relationshipLabel(name: string, targets: string[]): string {
    if (targets.length === 1) return `${name} joins ${targets[0]}`;
    const last = targets[targets.length - 1];
    return `${name} joins ${targets.slice(0, -1).join(', ')} and ${last}`;
  }
}
