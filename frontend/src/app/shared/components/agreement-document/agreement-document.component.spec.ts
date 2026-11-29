import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AgreementDocumentComponent } from './agreement-document.component';

describe('AgreementDocumentComponent', () => {
  let fixture: ComponentFixture<AgreementDocumentComponent>;

  function render(provider: { name?: string | null; idNumber?: string | null; address?: string | null; signatureName?: string | null }) {
    fixture = TestBed.createComponent(AgreementDocumentComponent);
    const ref = fixture.componentRef;
    ref.setInput('customerName', 'Client');
    ref.setInput('customerIdNumber', '1');
    ref.setInput('customerAddress', 'a');
    ref.setInput('program', 'P');
    ref.setInput('paymentTerms', 'monthly');
    ref.setInput('agreementDate', '2026-01-01');
    ref.setInput('providerName', provider.name ?? null);
    ref.setInput('providerIdNumber', provider.idNumber ?? null);
    ref.setInput('providerAddress', provider.address ?? null);
    ref.setInput('providerSignatureName', provider.signatureName ?? null);
    fixture.detectChanges();
    return (fixture.nativeElement as HTMLElement).textContent ?? '';
  }

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [AgreementDocumentComponent] }).compileComponents();
  });

  it('shows safe placeholders when no provider details are configured', () => {
    const text = render({});
    expect(text).toContain('[שם נותנת השירות]');
    expect(text).toContain('[ת.ז]');
    expect(text).toContain('[כתובת]');
  });

  it('shows the configured provider details (fake values)', () => {
    const text = render({ name: 'Test Provider', idNumber: '000000018', address: '1 Example Street', signatureName: 'T. Provider' });
    expect(text).toContain('Test Provider');
    expect(text).toContain('000000018');
    expect(text).toContain('1 Example Street');
    expect(text).toContain('T. Provider');
    expect(text).not.toContain('[ת.ז]');
  });

  it('falls back to the provider name for the signature line', () => {
    const signature = (render({ name: 'Test Provider' }), fixture.nativeElement as HTMLElement).querySelector('.signature-cursive');
    expect(signature?.textContent?.trim()).toBe('Test Provider');
  });
});
