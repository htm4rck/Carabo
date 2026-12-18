export interface EmitLine {
  productCode: string;
  productName: string;
  quantity: number;
  unitPrice: number;
  discount: number | null;
}

export interface EmitForm {
  docType: string;
  currency: string;
  series: string;
  number: number | null;
  issueDate: string;
  receiver: { docType: string; doc: string; name: string; address: string };
  reference: {
    docType: string;
    series: string;
    number: number;
    reasonCode: string;
    reason: string;
  };
  lines: EmitLine[];
}

export interface ManualEmission extends Omit<EmitForm, 'number' | 'reference'> {
  readonly externalId: string;
  readonly number: number;
  readonly reference?: EmitForm['reference'];
}

export interface EmissionResult {
  id: string | null;
  externalId: string | null;
  fullNumber: string | null;
  status: string;
  sunatResponse?: string | null;
}

export function newLine(): EmitLine {
  return { productCode: '', productName: '', quantity: 1, unitPrice: 0, discount: 0 };
}

export function newEmitForm(): EmitForm {
  return {
    docType: '01',
    currency: 'PEN',
    series: '',
    number: null,
    issueDate: new Intl.DateTimeFormat('sv-SE', {
      timeZone: 'America/Lima',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
    }).format(),
    receiver: { docType: '6', doc: '', name: '', address: '' },
    reference: { docType: '01', series: '', number: 0, reasonCode: '', reason: '' },
    lines: [newLine()],
  };
}

export function fiscalNumberIsValid(value: number | null): value is number {
  return value !== null && Number.isInteger(value) && value > 0 && value <= 99_999_999;
}

export function createEmission(form: EmitForm, externalId: string): ManualEmission | null {
  const series = form.series.trim().toUpperCase();
  const note = form.docType === '07' || form.docType === '08';
  if (
    !['01', '03', '07', '08'].includes(form.docType) ||
    !fiscalNumberIsValid(form.number) ||
    !/^[FB][A-Z0-9]{3}$/.test(series) ||
    (form.docType === '01' && !series.startsWith('F')) ||
    (form.docType === '03' && !series.startsWith('B')) ||
    !/^[0-9]{4}-[0-9]{2}-[0-9]{2}$/.test(form.issueDate) ||
    !form.receiver.name.trim() ||
    !form.lines.length ||
    form.lines.some(
      (line) =>
        !line.productName.trim() ||
        !Number.isFinite(line.quantity) ||
        line.quantity <= 0 ||
        !Number.isFinite(line.unitPrice) ||
        line.unitPrice <= 0 ||
        !Number.isFinite(line.discount ?? 0) ||
        (line.discount ?? 0) < 0 ||
        (line.discount ?? 0) > line.quantity * line.unitPrice,
    )
  ) {
    return null;
  }

  const reference = {
    ...form.reference,
    series: form.reference.series.trim().toUpperCase(),
    reason: form.reference.reason.trim(),
  };
  if (
    note &&
    (!['01', '03'].includes(reference.docType) ||
      !fiscalNumberIsValid(reference.number) ||
      !reference.reason ||
      !/^[FB][A-Z0-9]{3}$/.test(reference.series) ||
      reference.series[0] !== series[0] ||
      (reference.docType === '01' ? reference.series[0] !== 'F' : reference.series[0] !== 'B') ||
      !/^[0-9]{2}$/.test(reference.reasonCode))
  ) {
    return null;
  }

  return {
    externalId,
    docType: form.docType,
    currency: form.currency,
    series,
    number: form.number,
    issueDate: form.issueDate,
    receiver: {
      ...form.receiver,
      doc: form.receiver.doc.trim(),
      name: form.receiver.name.trim(),
    },
    lines: form.lines.map((line) => ({
      ...line,
      productCode: line.productCode.trim(),
      productName: line.productName.trim(),
      discount: line.discount ?? 0,
    })),
    ...(note ? { reference } : {}),
  };
}

export function restoreEmission(raw: string): ManualEmission {
  const stored = JSON.parse(raw) as ManualEmission | null;
  if (
    !stored ||
    typeof stored.externalId !== 'string' ||
    !/^[0-9a-f-]{36}$/i.test(stored.externalId) ||
    !createEmission(
      { ...stored, reference: stored.reference ?? newEmitForm().reference },
      stored.externalId,
    )
  ) {
    throw new Error('Intención de emisión inválida');
  }
  return stored;
}
