import { Component, inject } from '@angular/core';
import { CommonModule } from '@angular/common';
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
  imports: [CommonModule, ButtonModule, MenuModule, IconComponent, NotificationPopoverComponent],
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

  accountItems(): MenuItem[] {
    const items: MenuItem[] = [
      {
        label: this.layout.locale() === 'ar' ? 'Language · العربية' : 'Language · English',
        icon: 'pi pi-globe',
        command: () => this.layout.toggleLocale()
      },
      {
        label: `Theme · ${this.themeService.preference()}`,
        icon: this.themeService.currentTheme() === 'dark' ? 'pi pi-sun' : 'pi pi-moon',
        command: () => this.themeService.cyclePreference()
      }
    ];
    if (this.authService.isAuthenticated()) {
      items.push({ label: 'Sign out', icon: 'pi pi-sign-out', command: () => this.authService.logout() });
    }
    return items;
  }
}
