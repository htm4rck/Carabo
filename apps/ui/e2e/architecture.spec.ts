import { test, expect, type Page } from '@playwright/test';
import { createHash } from 'node:crypto';
import { mockProtectedLogin } from './protected-login.fixture';
async function isolate(page: Page) {
  await page.route('**/*', (route) => {
    const url = new URL(route.request().url());
    if (url.hostname !== '127.0.0.1' && url.hostname !== 'localhost') return route.abort();
    return route.continue();
  });
}
const token = () =>
  `header.${Buffer.from(JSON.stringify({ exp: Math.floor(Date.now() / 1000) + 1800 })).toString('base64url')}.synthetic`;
const profile = () => ({
  success: true,
  data: {
    auth: { token: token(), expiresAt: new Date(Date.now() + 1800000).toISOString() },
    user: {
      userCode: 'U11111111111',
      nif: '11111111111',
      firstName: 'Test',
      lastName: 'User',
      email: 'fixture@example.invalid',
      isActive: true,
      isVerified: true,
    },
    businesses: [
      {
        businessCode: 'B11111111111',
        defaultRoleCode: 'SELLER_COLUMBA',
        isActive: true,
        business: { businessName: 'First company' },
      },
    ],
    applications: [],
    licenses: [],
    licenseType: 'professional',
  },
});

const prefix = '/carabo/ui/';
async function carabo(page: Page, manualCapture = true) {
  await isolate(page);
  const seen: { path: string; business: string | undefined }[] = [];
  let unauthorized = false;
  await mockProtectedLogin(page, (route) => route.fulfill({ json: profile() }));
  await page.route('**/carabo/api/**', async (route) => {
    const path = new URL(route.request().url()).pathname,
      business = route.request().headers()['business-code'];
    seen.push({ path, business });
    if (path.endsWith('/access/businesses'))
      return route.fulfill({
        json: [
          {
            businessCode: 'B11111111111',
            businessName: 'First company',
            manualCapture,
            defaultRoleCode: 'ADMIN_Carabo',
            isActive: true,
            roles: ['ADMIN_Carabo'],
          },
          {
            businessCode: 'B22222222222',
            businessName: 'Second company',
            manualCapture,
            defaultRoleCode: 'ADMIN_Carabo',
            isActive: true,
            roles: ['ADMIN_Carabo'],
          },
        ],
      });
    if (path.endsWith('/health'))
      return route.fulfill({
        json: { version: 'fixture', buildDate: 'synthetic', commit: 'synthetic' },
      });
    if (path.endsWith('/documents'))
      return route.fulfill(
        unauthorized
          ? { status: 401, json: {} }
          : { json: { items: [], total: 0, offset: 0, limit: 25 } },
      );
    return route.fulfill({ json: [] });
  });
  return {
    seen,
    expire: () => {
      unauthorized = true;
    },
  };
}
async function signIn(page: Page) {
  await page.goto(prefix + 'login');
  await page.locator('input[autocomplete="username"]').fill('fixture@example.invalid');
  await page.locator('input[autocomplete="current-password"]').fill('synthetic-password');
  await page.locator('form button[type="submit"]').click();
  await expect(page).toHaveURL(/\/carabo\/ui\/$/);
}

for (const width of [1440, 390]) {
  test(`shows the fiscal rejection reason and its full decimal detail at ${width}`, async ({
    page,
  }) => {
    await page.setViewportSize({ width, height: 1000 });
    await carabo(page);
    await page.route('**/carabo/api/documents*', (route) =>
      route.fulfill({
        json: {
          items: [
            {
              id: 'rejected-receipt',
              fullNumber: 'B001-00000004',
              docType: '03',
              docTypeName: 'Boleta',
              status: 'REJECTED',
              total: 79,
              currency: 'PEN',
              receiverName: 'Cliente de prueba',
              receiverDoc: '12345678',
              issueDate: '2026-11-01',
              createdAt: '2026-11-01T14:49:19Z',
              timeZone: 'America/Lima',
              businessCode: 'B11111111111',
              externalId: 'fixture',
              hashCode: '',
              sunatResponse:
                'El valor de venta unitario no cumple con el formato establecido - Detalle: ticket: 1793546058930 error: Error en la linea: 1: 2369 (nodo: "cac:Price/cbc:PriceAmount" valor: "66.94915254237289")',
            },
          ],
          total: 1,
          offset: 0,
          limit: 25,
        },
      }),
    );
    await signIn(page);
    await page.goto(prefix + 'documents');
    const response = page.locator('app-fiscal-response:visible');
    await expect(response.getByText('SUNAT 2369', { exact: true })).toBeVisible();
    await expect(
      response.getByText('El valor de venta unitario no cumple con el formato establecido', {
        exact: true,
      }),
    ).toBeVisible();
    await expect(response.locator('details')).not.toHaveAttribute('open', '');
    await response.getByText('Detalle de la respuesta', { exact: true }).click();
    await expect(response.locator('details p')).toContainText('66.94915254237289');
    await expect(response.locator('details p')).toBeVisible();
  });
}

test('protects private fiscal routes without loading the private shell', async ({ page }) => {
  await carabo(page);
  await page.goto(prefix + 'documents');
  await expect(page).toHaveURL(/\/login$/);
  expect(await page.locator('app-sidebar').count()).toBe(0);
});
test('discovers authorized companies and scopes document requests after reload', async ({
  page,
}) => {
  const { seen } = await carabo(page);
  await signIn(page);
  await page.goto(prefix + 'documents');
  await expect
    .poll(() =>
      seen.some((call) => call.path.endsWith('/documents') && call.business === 'B11111111111'),
    )
    .toBe(true);
  await page.reload();
  await expect(page.getByRole('banner')).toBeVisible();
  await expect
    .poll(() => seen.filter((call) => call.path.endsWith('/documents')).length)
    .toBeGreaterThan(1);
  await page.getByRole('combobox', { name: 'Empresa activa' }).selectOption('B22222222222');
  await expect(page.getByRole('combobox', { name: 'Empresa activa' })).toHaveValue('B22222222222');
  await expect
    .poll(() =>
      seen.some((call) => call.path.endsWith('/documents') && call.business === 'B22222222222'),
    )
    .toBe(true);
});
test('returns to authentication when the current API session is rejected', async ({ page }) => {
  const state = await carabo(page);
  await signIn(page);
  state.expire();
  await page.goto(prefix + 'documents');
  await expect(page).toHaveURL(/\/login$/);
});

test('signs in when a previous Tordo cookie session requires its CSRF proof', async ({
  page,
  context,
}) => {
  await carabo(page);
  const session = 'synthetic-existing-tordo-session';
  const proof = createHash('sha256')
    .update('tordo-csrf:' + session)
    .digest('base64url');
  await context.addCookies([
    {
      name: '__Host-tordo-session',
      value: session,
      domain: '127.0.0.1',
      path: '/',
      secure: true,
      httpOnly: true,
      sameSite: 'Lax',
    },
    {
      name: '__Host-tordo-xsrf',
      value: proof,
      domain: '127.0.0.1',
      path: '/',
      secure: true,
      sameSite: 'Lax',
    },
  ]);
  let verified = false;
  await mockProtectedLogin(page, async (route) => {
    const headers = await route.request().allHeaders();
    verified =
      headers['x-tordo-csrf'] === proof &&
      headers['cookie']?.includes('__Host-tordo-session=' + session) === true;
    return route.fulfill(
      verified
        ? { json: profile() }
        : { status: 403, json: { success: false, errorCode: 'CSRF_DENIED' } },
    );
  });
  await signIn(page);
  expect(verified).toBe(true);
});

for (const width of [1440, 390]) {
  test(`requires fiscal acceptance for printable guide PDFs at width ${width}`, async ({
    page,
  }) => {
    await page.setViewportSize({ width, height: 900 });
    await carabo(page);
    const states = ['BLOCKED_CONFIGURATION', 'SENT', 'REJECTED', 'ACCEPTED'];
    await page.route('**/carabo/api/dispatch-guides*', (route) =>
      route.fulfill({
        json: states.map((status, index) => ({
          id: 'guide-' + index,
          fullNumber: index === 0 ? null : 'T001-' + index,
          status,
          issueDate: '2026-10-31',
          receiverName: 'Receptor de prueba',
          receiverDoc: '87654321',
          originAddress: 'Origen',
          destinationAddress: 'Destino',
          transportAuthorized: index === 3,
          sunatResponse: index === 2 ? '2335: Documento rechazado' : 'Estado fiscal ' + status,
          hashCode: index === 0 ? null : 'digest',
          ticket: index > 0 ? 'ticket' : null,
        })),
      }),
    );
    await signIn(page);
    await page.goto(prefix + 'dispatch-guides');
    const buttons = page.getByRole('button', { name: 'Descargar PDF de traslado', exact: true });
    await expect(buttons).toHaveCount(4);
    for (let index = 0; index < 3; index++) await expect(buttons.nth(index)).toBeDisabled();
    await expect(buttons.nth(3)).toBeEnabled();
    await expect(page.getByText('No habilita el traslado', { exact: true })).toHaveCount(3);
    await expect(page.getByText('2335: Documento rechazado', { exact: true })).toBeVisible();
  });
}

for (const width of [1440, 390]) {
  test(`shows persisted GRE errors and the scheduled retry without creating another guide at ${width}`, async ({
    page,
  }) => {
    await page.setViewportSize({ width, height: 1000 });
    await carabo(page);
    let retries = 0,
      emissions = 0;
    const row = {
      id: 'gre-existing',
      fullNumber: 'T001-1',
      status: 'RETRY_PENDING',
      receiverName: 'Fixture',
      receiverDoc: '12345678',
      issueDate: '2026-10-31',
      originAddress: 'Origen',
      destinationAddress: 'Destino',
      sunatResponse: 'Resultado guardado de prueba',
      transportAuthorized: false,
      updatedAt: '2026-10-31T18:09:45Z',
      nextRetryAt: '2026-10-31T18:17:45Z',
      retryCount: 4,
      maxRetryCount: 8,
      automaticRetry: true,
      canRetry: true,
      retryAction: 'SEND',
    };
    await page.route('**/carabo/api/dispatch-guides**', async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/retry')) {
        retries++;
        return route.fulfill({ status: 202, json: row });
      }
      if (path.endsWith('/emit')) {
        emissions++;
        return route.fulfill({ status: 500, json: {} });
      }
      return route.fulfill({
        json: [
          row,
          {
            ...row,
            id: 'gre-beta',
            canRetry: false,
            automaticRetry: false,
            status: 'BLOCKED_CONFIGURATION',
            retryBlocker:
              'El ambiente BETA no tiene un canal de recepción GRE 2.0 de pruebas en SUNAT',
          },
          {
            ...row,
            id: 'gre-uncertain',
            canRetry: false,
            automaticRetry: false,
            status: 'SIGNED',
            retryBlocker: 'Requiere conciliación antes de reenviar',
          },
        ],
      });
    });
    await signIn(page);
    await page.goto(prefix + 'dispatch-guides');
    await expect(page.getByText('Resultado guardado de prueba', { exact: true })).toHaveCount(3);
    await expect(
      page.getByText('Próximo intento: 31/10/2026 13:17:45 · Lima', { exact: true }),
    ).toBeVisible();
    await expect(
      page.getByText(
        'El ambiente BETA no tiene un canal de recepción GRE 2.0 de pruebas en SUNAT',
        { exact: true },
      ),
    ).toBeVisible();
    await expect(
      page.getByRole('button', { name: 'Solicitar reintento', exact: true }),
    ).toHaveCount(1);
    await page.getByRole('button', { name: 'Solicitar reintento', exact: true }).click();
    await expect.poll(() => retries).toBe(1);
    expect(emissions).toBe(0);
  });
}

test('recovers a manual fiscal intent after losing the response and reloading', async ({
  page,
}) => {
  await carabo(page);
  const submissions: { key: string; body: Record<string, unknown> }[] = [];
  await page.route('**/carabo/api/documents/emit', (route) => {
    const request = route.request();
    const key = request.headers()['idempotency-key'];
    const body = request.postDataJSON() as Record<string, unknown>;
    submissions.push({ key, body });
    if (submissions.length === 1) return route.abort('connectionreset');
    return route.fulfill({
      json: {
        id: 'fixture-document',
        fullNumber: 'F001-00000012',
        status: 'ACCEPTED',
        externalId: key,
      },
    });
  });
  const consultations: string[] = [];
  await page.route('**/carabo/api/documents/external/*', (route) => {
    consultations.push(new URL(route.request().url()).pathname);
    return route.fulfill({ status: 404, json: { code: 'NOT_FOUND' } });
  });

  await signIn(page);
  await page.goto(prefix + 'emit');
  await page.getByRole('heading', { name: 'Emisión Manual' }).waitFor();
  const emit = page.getByRole('button', { name: 'Emitir documento' });
  await expect(emit).toBeDisabled();
  await page.locator('input[name=series]').fill('F001');
  await page.locator('input[name=receiverDoc]').fill('22222222222');
  await page.locator('input[name=receiverName]').fill('Cliente ficticio');
  await page.locator('input[name=productName-0]').fill('Artículo ficticio');
  await page.locator('input[name=unitPrice-0]').fill('35');
  await expect(emit).toBeDisabled();
  await page.getByRole('spinbutton', { name: 'Correlativo asignado' }).fill('12');
  await emit.click();
  await expect(page.getByText(/No se confirmó el resultado/)).toBeVisible();
  expect(submissions).toHaveLength(1);
  expect(submissions[0].body).toMatchObject({
    series: 'F001',
    number: 12,
    externalId: submissions[0].key,
  });

  await page.reload();
  await expect(page.getByRole('heading', { name: 'Solicitud guardada' })).toBeVisible();
  await page.getByRole('combobox', { name: 'Empresa activa' }).selectOption('B22222222222');
  await expect(page.getByRole('heading', { name: 'Solicitud guardada' })).toHaveCount(0);
  await page.getByRole('combobox', { name: 'Empresa activa' }).selectOption('B11111111111');
  await expect(page.getByRole('heading', { name: 'Solicitud guardada' })).toBeVisible();
  await page.getByRole('button', { name: 'Consultar estado' }).click();
  await expect(page.getByText(/La intención aún no aparece/)).toBeVisible();
  expect(consultations).toEqual(['/carabo/api/documents/external/' + submissions[0].key]);
  await page.getByRole('button', { name: 'Reenviar solicitud' }).click();
  await expect(page.getByText('Comprobante F001-00000012')).toBeVisible();
  expect(submissions[1]).toEqual(submissions[0]);
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Solicitud guardada' })).toHaveCount(0);
  expect(submissions).toHaveLength(2);
});

test('integrated company keeps documents but denies manual capture on a direct URL', async ({
  page,
}) => {
  const { seen } = await carabo(page, false);
  await signIn(page);
  await expect(page.locator('a[href$="/emit"]')).toHaveCount(0);
  await page.goto(prefix + 'emit');
  await expect(page).toHaveURL(/\/documents$/);
  await expect(page.locator('a[href$="/emit"]')).toHaveCount(0);
  expect(seen.some(({ path }) => path.endsWith('/documents/emit'))).toBe(false);
});
