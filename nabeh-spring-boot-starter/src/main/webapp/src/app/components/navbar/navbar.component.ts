import { Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { MenuItem } from 'primeng/api';
import { ButtonModule } from 'primeng/button';
import { MenuModule } from 'primeng/menu';
import { ThemeService } from '../../core/services/theme.service';
import { ChatService } from '../../core/services/chat.service';
import { AuthService } from '../../core/services/auth.service';
import { LayoutService } from '../../core/services/layout.service';
import { NotificationService } from '../../core/services/notification.service';
import { SchemaService } from '../../core/services/schema.service';
import { IconComponent } from '../icon/icon.component';
import { NotificationPopoverComponent } from '../notification-popover/notification-popover.component';

@Component({
  selector: 'nabeh-navbar',
  standalone: true,
  imports: [CommonModule, ButtonModule, MenuModule, TranslocoPipe, IconComponent, NotificationPopoverComponent],
  templateUrl: './navbar.component.html',
  styleUrls: ['./navbar.component.scss']
})
export class NavbarComponent {
  readonly themeService = inject(ThemeService);
  readonly chatService = inject(ChatService);
  readonly authService = inject(AuthService);
  readonly layout = inject(LayoutService);
  readonly notificationService = inject(NotificationService);
  readonly schemaService = inject(SchemaService);
  private readonly transloco = inject(TranslocoService, { optional: true });

  accountItems(): MenuItem[] {
    const active = this.layout.locale().toLowerCase();
    const locales = this.layout.availableLocales();
    const languageItems: MenuItem[] =
      locales.length > 1
        ? locales.map(loc => ({
            label: this.t('common.language', { nativeName: loc.nativeName }, `Language · ${loc.nativeName}`),
            icon: loc.tag.toLowerCase() === active ? 'pi pi-check' : 'pi pi-globe',
            command: () => this.layout.selectLocale(loc.tag)
          }))
        : [];

    const items: MenuItem[] = [
      ...languageItems,
      {
        label: this.t('common.theme', { mode: this.themeService.preference() }, `Theme · ${this.themeService.preference()}`),
        icon: this.themeService.currentTheme() === 'dark' ? 'pi pi-sun' : 'pi pi-moon',
        command: () => this.themeService.cyclePreference()
      }
    ];
    if (this.authService.isAuthenticated()) {
      items.push({
        label: this.t('common.signOut', {}, 'Sign out'),
        icon: 'pi pi-sign-out',
        command: () => this.authService.logout()
      });
    }
    return items;
  }

  private t(key: string, params: Record<string, unknown>, fallback: string): string {
    if (!this.transloco) return fallback;
    const translated = this.transloco.translate(key, params);
    return translated && translated !== key ? translated : fallback;
  }
}
