import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree, provideRouter } from '@angular/router';
import { AuthService, AuthUser } from '../services/auth.service';
import { legacyAgreementsGuard } from './legacy-agreements.guard';

describe('legacyAgreementsGuard (LEGACY, tenant #1 only)', () => {
  function run(user: AuthUser | null) {
    TestBed.configureTestingModule({
      providers: [provideRouter([]), { provide: AuthService, useValue: { currentUser: signal(user) } }],
    });
    return TestBed.runInInjectionContext(() => legacyAgreementsGuard({} as ActivatedRouteSnapshot, {} as RouterStateSnapshot));
  }
  const user = (legacyAgreements: boolean): AuthUser => ({ id: '1', email: 'a@x.test', name: 'A', role: 'ADMIN', legacyAgreements });

  it('lets tenant #1 open the agreement page', () => {
    expect(run(user(true))).toBeTrue();
  });

  it('redirects every other tenant to the dashboard', () => {
    const result = run(user(false));
    expect(result instanceof UrlTree).toBeTrue();
    expect(TestBed.inject(Router).serializeUrl(result as UrlTree)).toBe('/dashboard');
  });

  it('redirects when no user is known', () => {
    expect(run(null) instanceof UrlTree).toBeTrue();
  });
});
