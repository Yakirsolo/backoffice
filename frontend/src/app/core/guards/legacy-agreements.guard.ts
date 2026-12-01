import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { AuthService } from '../services/auth.service';

/**
 * LEGACY - the agreement generator exists only for tenant #1 (Doreen) and is planned for removal.
 * Runs after authGuard (parent route), so the current user is already known. The backend enforces
 * the same rule (legacy.LegacyAgreements); this only keeps other tenants off a page that would 404.
 */
export const legacyAgreementsGuard: CanActivateFn = () =>
  inject(AuthService).currentUser()?.legacyAgreements === true || inject(Router).createUrlTree(['/dashboard']);
