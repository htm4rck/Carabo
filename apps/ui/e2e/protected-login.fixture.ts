import { generateKeyPairSync } from 'node:crypto';
import { expect, type Page, type Route } from '@playwright/test';
import { LoginKeyRing } from '@tordo-io/login-security/server';

export async function mockProtectedLogin(page: Page, respond: (route: Route) => Promise<void>) {
  const { privateKey } = generateKeyPairSync('rsa', {
    modulusLength: 2048,
    publicKeyEncoding: { type: 'spki', format: 'pem' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  });
  const audience = 'tordo.admin.login';
  const ring = await LoginKeyRing.fromPrivatePems([privateKey]);
  const usedNonces = new Set<string>();
  await page.route('**/auth/login-key', (route) =>
    route.fulfill({ json: ring.publicKey(audience) }),
  );
  await page.route('**/auth/login/encrypted', async (route) => {
    expect(route.request().headers()['x-tordo-session']).toBe('bearer');
    const { payload } = route.request().postDataJSON() as {
      payload: string;
    };
    const credentials = await ring.decrypt(payload, audience, {
      consumeNonce: async (_audience, id) => {
        if (usedNonces.has(id)) return false;
        usedNonces.add(id);
        return true;
      },
    });
    expect(credentials).toEqual({
      user: 'fixture@example.invalid',
      password: 'synthetic-password',
    });
    await respond(route);
  });
}
