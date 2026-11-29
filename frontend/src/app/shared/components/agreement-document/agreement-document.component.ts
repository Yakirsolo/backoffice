import { Component, Input } from '@angular/core';
import { formatDate, formatLegalDate } from '../../status-utils';

@Component({
  selector: 'app-agreement-document',
  standalone: true,
  templateUrl: './agreement-document.component.html',
  styleUrl: './agreement-document.component.scss'
})
export class AgreementDocumentComponent {
  @Input({ required: true }) customerName = '';
  @Input({ required: true }) customerIdNumber = '';
  @Input({ required: true }) customerAddress = '';
  @Input({ required: true }) program = '';
  @Input() durationMonths: number | null = null;
  @Input() price: number | null = null;
  @Input({ required: true }) paymentTerms = '';
  @Input({ required: true }) agreementDate = '';

  // The service provider (coach) is a party to the agreement. Their details come from the server
  // (GET /agreements/provider, or the public signing response) - never hard-code personal data here.
  @Input() providerName: string | null = null;
  @Input() providerIdNumber: string | null = null;
  @Input() providerAddress: string | null = null;
  @Input() providerSignatureName: string | null = null;

  get providerNameLabel(): string {
    return this.providerName || '[שם נותנת השירות]';
  }

  get providerIdLabel(): string {
    return this.providerIdNumber || '[ת.ז]';
  }

  get providerAddressLabel(): string {
    return this.providerAddress || '[כתובת]';
  }

  get signatureLabel(): string {
    return this.providerSignatureName || this.providerName || '';
  }

  get legalDateLabel(): string {
    return formatLegalDate(this.agreementDate);
  }

  get shortDateLabel(): string {
    return formatDate(this.agreementDate);
  }
}
