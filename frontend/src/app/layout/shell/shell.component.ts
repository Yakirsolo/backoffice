import { Component, computed, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import {
  LucideCalendar,
  LucideChartColumn,
  LucideCreditCard,
  LucideFileSignature,
  LucideHouse,
  LucideLogOut,
  LucidePlus,
  LucideReceipt,
  LucideScale,
  LucideSettings,
  LucideSquareCheck,
  LucideUsers
} from '@lucide/angular';
import { FULL_PAGE_NAVIGATE } from '../../core/navigation/full-page-navigate';
import { AuthService } from '../../core/services/auth.service';

interface NavItem {
  label: string;
  path: string;
}

@Component({
  selector: 'app-shell',
  standalone: true,
  imports: [
    RouterLink, RouterLinkActive, RouterOutlet,
    LucideHouse, LucideUsers, LucideCalendar, LucideCreditCard,
    LucideSquareCheck, LucideChartColumn, LucideSettings,
    LucidePlus, LucideLogOut, LucideScale, LucideFileSignature, LucideReceipt
  ],
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.scss'
})
export class ShellComponent {
  private authService = inject(AuthService);
  private fullPageNavigate = inject(FULL_PAGE_NAVIGATE);

  currentUser = this.authService.currentUser;

  private allNavItems: NavItem[] = [
    { label: 'דשבורד', path: '/dashboard' },
    { label: 'לקוחות', path: '/customers' },
    { label: 'הסכמים', path: '/agreement' }, // LEGACY: Doreen-only (tenant #1), see legacyAgreementsGuard
    { label: 'יומן', path: '/calendar' },
    { label: 'תשלומים', path: '/payments' },
    { label: 'הוצאות', path: '/expenses' },
    { label: 'משימות', path: '/todos' },
    { label: 'אנליטיקה', path: '/analytics' },
    { label: 'הגדרות', path: '/settings' }
  ];

  navItems = computed(() => this.allNavItems.filter(item =>
    item.path !== '/agreement' || this.currentUser()?.legacyAgreements === true));

  logout() {
    // Full page load (not router navigation) so cached data of this coach never shows to the next sign-in.
    const leave = () => this.fullPageNavigate('/login');
    this.authService.logout().subscribe({ complete: leave, error: leave });
  }
}
