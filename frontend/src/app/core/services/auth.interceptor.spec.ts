import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { throwError } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { FULL_PAGE_NAVIGATE } from '../navigation/full-page-navigate';
import { authInterceptor } from './auth.interceptor';
import { AuthService } from './auth.service';

describe('authInterceptor', () => {
  it('does a full page load of /login when the session cannot be refreshed, so no previous coach data stays in memory', () => {
    const fullPageNavigate = jasmine.createSpy('fullPageNavigate');
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: { accessToken: signal('expired'), refresh: () => throwError(() => new Error('refresh failed')) } },
        { provide: FULL_PAGE_NAVIGATE, useValue: fullPageNavigate },
      ],
    });

    TestBed.inject(HttpClient).get(`${API_BASE_URL}/customers`).subscribe({ error: () => {} });
    TestBed.inject(HttpTestingController)
      .expectOne(`${API_BASE_URL}/customers`)
      .flush(null, { status: 401, statusText: 'Unauthorized' });

    expect(fullPageNavigate).toHaveBeenCalledOnceWith('/login');
  });
});
