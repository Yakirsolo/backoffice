import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, switchMap } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';

/** The coach named on the agreement; sourced from server configuration. Unset fields are null. */
export interface ServiceProvider {
  name: string | null;
  idNumber: string | null;
  address: string | null;
  signatureName: string | null;
}

export interface PublicAgreement {
  customerName: string;
  customerIdNumber: string;
  customerAddress: string;
  program: string;
  durationMonths: number | null;
  price: number | null;
  paymentTerms: string;
  agreementDate: string;
  provider: ServiceProvider;
}

@Injectable({ providedIn: 'root' })
export class PublicSigningService {
  private http = inject(HttpClient);

  getAgreement(token: string): Observable<PublicAgreement> {
    return this.http.get<PublicAgreement>(`${API_BASE_URL}/public/sign/${token}`);
  }

  submitSignedPdf(token: string, pdfBlob: Blob): Observable<void> {
    return this.http.post<{ uploadUrl: string; storageKey: string }>(
      `${API_BASE_URL}/public/sign/${token}/upload-url`, {}
    ).pipe(
      switchMap(({ uploadUrl }) =>
        this.http.put(uploadUrl, pdfBlob, { headers: { 'Content-Type': 'application/pdf' } }).pipe(
          switchMap(() =>
            this.http.post<void>(`${API_BASE_URL}/public/sign/${token}/complete`, {})
          )
        )
      )
    );
  }
}
