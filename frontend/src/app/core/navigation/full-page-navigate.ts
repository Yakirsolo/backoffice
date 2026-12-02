import { InjectionToken } from '@angular/core';

/**
 * Loads a URL as a real page load, throwing away all in-memory app state (cached customers, payments, etc.).
 * Used when leaving an account, so the next person to sign in on this tab never sees the previous coach's data.
 * Injectable so tests can replace it.
 */
export const FULL_PAGE_NAVIGATE = new InjectionToken<(url: string) => void>('FULL_PAGE_NAVIGATE', {
  providedIn: 'root',
  factory: () => (url: string) => window.location.assign(url),
});
