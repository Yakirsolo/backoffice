import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';
import { FULL_PAGE_NAVIGATE } from '../../core/navigation/full-page-navigate';
import { AuthService, AuthUser } from '../../core/services/auth.service';
import { ShellComponent } from './shell.component';

describe('ShellComponent logout', () => {
  function logoutWith(logoutResult: () => unknown): jasmine.Spy {
    const fullPageNavigate = jasmine.createSpy('fullPageNavigate');
    TestBed.configureTestingModule({
      imports: [ShellComponent],
      providers: [
        provideRouter([]),
        { provide: AuthService, useValue: { currentUser: signal(null), logout: logoutResult } },
        { provide: FULL_PAGE_NAVIGATE, useValue: fullPageNavigate },
      ],
    });
    TestBed.createComponent(ShellComponent).componentInstance.logout();
    return fullPageNavigate;
  }

  it('does a full page load of /login after logging out, so no previous coach data stays in memory', () => {
    expect(logoutWith(() => of(undefined))).toHaveBeenCalledOnceWith('/login');
  });

  it('still does a full page load of /login when the logout request fails', () => {
    expect(logoutWith(() => throwError(() => new Error('network down')))).toHaveBeenCalledOnceWith('/login');
  });
});

describe('ShellComponent navigation', () => {
  function navPaths(legacyAgreements: boolean): string[] {
    const user: AuthUser = { id: '1', email: 'a@x.test', name: 'A', role: 'ADMIN', legacyAgreements };
    TestBed.configureTestingModule({
      imports: [ShellComponent],
      providers: [provideRouter([]), { provide: AuthService, useValue: { currentUser: signal(user), logout: () => ({ subscribe: () => {} }) } }],
    });
    const fixture = TestBed.createComponent(ShellComponent);
    return fixture.componentInstance.navItems().map(i => i.path);
  }

  it('shows the Agreements tab for tenant #1 (LEGACY)', () => {
    expect(navPaths(true)).toContain('/agreement');
  });

  it('hides the Agreements tab for every other tenant, keeping the rest', () => {
    const paths = navPaths(false);
    expect(paths).not.toContain('/agreement');
    expect(paths).toContain('/customers');
    expect(paths).toContain('/settings');
  });
});
