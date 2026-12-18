import { createEmission, newEmitForm, restoreEmission } from './manual-emission';

const externalId = '11111111-1111-4111-8111-111111111111';

function fixture() {
  const form = newEmitForm();
  form.series = 'F001';
  form.number = 12;
  form.receiver = { docType: '6', doc: '22222222222', name: 'Cliente ficticio', address: '' };
  form.lines[0].productName = 'Artículo ficticio';
  form.lines[0].unitPrice = 35;
  return form;
}

describe('Manual fiscal intent', () => {
  it('requires a valid and explicit fiscal number', () => {
    const form = fixture();
    for (const number of [null, 0, 1.5, 100_000_000]) {
      form.number = number;
      expect(createEmission(form, externalId)).toBeNull();
    }
  });

  it('retains the issue date, number and request of a receipt after reload', () => {
    const form = fixture();
    form.docType = '03';
    form.series = 'B001';
    form.issueDate = '2026-12-15';
    form.receiver.docType = '1';
    form.receiver.doc = '12345678';

    const request = createEmission(form, externalId);
    expect(request).toMatchObject({
      docType: '03',
      series: 'B001',
      number: 12,
      issueDate: form.issueDate,
    });
    const stored = JSON.stringify(request);
    form.lines[0].unitPrice = 50;
    expect(restoreEmission(stored)).toEqual(request);
    expect(restoreEmission(stored).lines[0].unitPrice).toBe(35);
  });

  for (const docType of ['07', '08']) {
    it(`preserves the fiscal reference of a note of type ${docType}`, () => {
      const form = fixture();
      form.docType = docType;
      form.reference = {
        docType: '01',
        series: 'F001',
        number: 9,
        reasonCode: '01',
        reason: 'Motivo de prueba',
      };
      const request = createEmission(form, externalId);
      expect(request?.reference).toEqual(form.reference);
      form.reference.series = 'B001';
      expect(createEmission(form, externalId)).toBeNull();
    });
  }
});
