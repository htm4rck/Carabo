import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXhr } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { EmitApi } from './emit-api.service';
import { createEmission, newEmitForm } from '../domain/manual-emission';
import { environment } from '../../../../environments/environment';
describe('Fiscal emission wire contract', () => {
  it('preserves an external id as the idempotency key and sends the original payload', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting()],
    });
    const api = TestBed.inject(EmitApi),
      requests = TestBed.inject(HttpTestingController);
    const form = newEmitForm();
    form.series = 'F001';
    form.number = 10;
    form.receiver.name = 'Cliente ficticio';
    form.receiver.doc = '22222222222';
    form.lines[0].productName = 'Artículo ficticio';
    form.lines[0].unitPrice = 100;
    const payload = createEmission(form, '11111111-1111-4111-8111-111111111111')!;
    api.emitDocument(payload).subscribe();
    const request = requests.expectOne(environment.apiUrl + '/documents/emit');
    expect(request.request.headers.get('Idempotency-Key')).toBe(payload.externalId);
    expect(request.request.body).toEqual(payload);
    request.flush({});
    requests.verify();
  });

  it('looks up the same intent without submitting a mutation', () => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXhr()), provideHttpClientTesting()],
    });
    const api = TestBed.inject(EmitApi);
    const requests = TestBed.inject(HttpTestingController);
    api.findEmission('synthetic-intent').subscribe();
    const request = requests.expectOne(environment.apiUrl + '/documents/external/synthetic-intent');
    expect(request.request.method).toBe('GET');
    request.flush({});
    requests.verify();
  });
});
