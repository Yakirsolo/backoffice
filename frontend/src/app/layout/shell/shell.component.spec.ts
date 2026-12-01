import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { AuthService, AuthUser } from '../../core/services/auth.service';
import { ShellComponent } from './shell.component';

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
