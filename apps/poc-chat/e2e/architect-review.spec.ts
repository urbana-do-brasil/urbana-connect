import { expect, test, type Page, type Route } from '@playwright/test';

type Decision = 'AWAITING_REVIEW' | 'APPROVED' | 'CHANGES_REQUESTED';

function queueItem() {
  return {
    briefingId: 'briefing-1',
    status: 'AWAITING_REVIEW',
    serviceType: 'DECOR_INTERIORES',
    serviceName: 'Decor Interiores',
    environmentName: 'Sala',
    submittedAt: '2026-11-19T12:00:00Z',
    revision: 1,
    photoCount: 1,
  };
}

function briefing(status: Decision = 'AWAITING_REVIEW', missingItems: string[] = []) {
  return {
    briefingId: 'briefing-1',
    serviceType: 'DECOR_INTERIORES',
    serviceName: 'Decor Interiores',
    status,
    submittedAt: '2026-11-19T12:00:00Z',
    reviewedAt: status === 'AWAITING_REVIEW' ? null : '2026-11-19T12:05:00Z',
    reviewedBy: status === 'AWAITING_REVIEW' ? null : 'arch-demo',
    missingItems,
    correctionFields: [] as string[],
    revision: 1,
    readyForScheduling: status === 'APPROVED',
    duplicate: false,
    draft: {
      environmentName: 'Sala',
      widthMeters: 3.5,
      lengthMeters: 4.2,
      ceilingMeters: null,
      notes: 'A porta fica à direita da janela.',
      updatedAt: '2026-11-19T12:00:00Z',
    },
    attachments: [{
      id: 'file-1',
      kind: 'PHOTO',
      contentType: 'image/jpeg',
      size: 128,
      url: '/api/briefing/architect/briefing-1/files/file-1',
    }],
    requirements: {
      minPhotos: 1,
      maxPhotos: 5,
      maxVideos: 1,
      videoRequired: false,
      measurementsRequired: true,
    },
  };
}

async function fulfilJson(route: Route, status: number, body: unknown) {
  await route.fulfill({
    status,
    contentType: 'application/json',
    body: JSON.stringify(body),
  });
}

async function reviewPanel(page: Page, api: (route: Route) => Promise<void>) {
  await page.route('**/api/briefing/architect/**', api);
  await page.goto('/painel/revisao?briefingId=briefing-1');
}

test.describe('revisão de briefing pela arquiteta', () => {
  test('consulta a unidade atribuída e aprova os materiais', async ({ page }) => {
    let status: Decision = 'AWAITING_REVIEW';

    await reviewPanel(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.headers().authorization !== 'Bearer arch-token') {
        await fulfilJson(route, 401, { error: 'PRINCIPAL_REQUIRED' });
        return;
      }
      if (request.method() === 'GET' && path.endsWith('/queue')) {
        await fulfilJson(route, 200, {
          items: status === 'AWAITING_REVIEW' ? [queueItem()] : [],
          waitingCount: status === 'AWAITING_REVIEW' ? 1 : 0,
        });
        return;
      }
      if (request.method() === 'GET' && path.endsWith('/briefing-1')) {
        await fulfilJson(route, 200, briefing(status));
        return;
      }
      if (request.method() === 'GET' && path.endsWith('/files/file-1')) {
        await route.fulfill({
          status: 200,
          contentType: 'image/jpeg',
          body: Buffer.from([0xff, 0xd8, 0xff, 0xe0]),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/review')) {
        status = 'APPROVED';
        await fulfilJson(route, 200, { ...briefing('APPROVED'), duplicate: false });
        return;
      }
      await fulfilJson(route, 404, { error: 'NOT_FOUND' });
    });

    await page.getByLabel(/credencial da arquiteta/i).fill('arch-token');
    await page.getByRole('button', { name: /entrar no painel/i }).click();

    await expect(page.getByRole('heading', { name: 'Aguardando revisão' })).toBeVisible();
    await expect(page.getByText('1 aguardando')).toBeVisible();
    await expect(page.getByRole('button', { name: /Sala · Decor Interiores/i })).toBeVisible();

    // The private link opens the assigned unit directly after authentication.
    await expect(page.getByRole('heading', { name: 'Briefing — Sala' })).toBeVisible();
    await expect(page.getByText('3.5 m')).toBeVisible();
    await expect(page.getByText('4.2 m')).toBeVisible();
    await expect(page.getByText('A porta fica à direita da janela.')).toBeVisible();
    await expect(page.getByRole('status')).toHaveText('Aguardando revisão');

    await page.getByRole('button', { name: /aprovar materiais/i }).click();
    await expect(page.getByText(/Materiais aprovados\. A unidade saiu da fila de revisão/)).toBeVisible();
    await expect(page.getByText(/Nenhum briefing aguardando revisão/)).toBeVisible();
  });

  test('registra os itens pendentes sem aprovar a unidade', async ({ page }) => {
    let missing: string[] = [];
    let released: string[] = [];

    await reviewPanel(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'GET' && path.endsWith('/queue')) {
        await fulfilJson(route, 200, {
          items: missing.length === 0 ? [queueItem()] : [],
          waitingCount: missing.length === 0 ? 1 : 0,
        });
        return;
      }
      if (request.method() === 'GET' && path.endsWith('/briefing-1')) {
        const result = briefing(missing.length === 0 ? 'AWAITING_REVIEW' : 'CHANGES_REQUESTED', missing);
        await fulfilJson(route, 200, { ...result, correctionFields: released });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/review')) {
        const body = request.postDataJSON() as {
          decision: string;
          missingItems: string[];
          correctionFields: string[];
        };
        expect(body.decision).toBe('CHANGES_REQUESTED');
        missing = body.missingItems;
        released = body.correctionFields;
        const result = briefing('CHANGES_REQUESTED', missing);
        await fulfilJson(route, 200, { ...result, correctionFields: released });
        return;
      }
      await fulfilJson(route, 404, { error: 'NOT_FOUND' });
    });

    await page.getByLabel(/credencial da arquiteta/i).fill('arch-token');
    await page.getByRole('button', { name: /entrar no painel/i }).click();
    await expect(page.getByRole('heading', { name: 'Briefing — Sala' })).toBeVisible();

    await page.getByRole('button', { name: /registrar pendências/i }).click();
    await expect(page.getByRole('alert')).toContainText(/liste ao menos um item/i);

    await page.getByLabel(/itens pendentes/i).fill('Falta uma foto da parede oposta.');
    await page.getByRole('button', { name: /registrar pendências/i }).click();
    await expect(page.getByRole('alert')).toContainText(/selecione ao menos um item editável/i);

    await page.getByRole('checkbox', { name: 'Fotos' }).check();
    await page.getByRole('checkbox', { name: 'Vídeo' }).check();
    await page.getByRole('button', { name: /registrar pendências/i }).click();

    await expect(page.getByText(/Pendências registradas/)).toBeVisible();
    await expect(page.getByText('Correções solicitadas')).toBeVisible();
    await expect(page.getByText('Falta uma foto da parede oposta.')).toBeVisible();
    await expect(page.getByText(/Campos liberados: Fotos, Vídeo/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /aprovar materiais/i })).toHaveCount(0);
  });

  test('recusa credencial inválida antes de mostrar a fila', async ({ page }) => {
    await page.route('**/api/briefing/architect/**', async (route) => {
      await fulfilJson(route, 401, { error: 'PRINCIPAL_REQUIRED' });
    });
    await page.goto('/painel/revisao');

    await page.getByLabel(/credencial da arquiteta/i).fill('invalid');
    await page.getByRole('button', { name: /entrar no painel/i }).click();

    await expect(page.getByRole('alert')).toContainText(/credencial da arquiteta inválida/i);
    await expect(page.getByRole('heading', { name: 'Aguardando revisão' })).toHaveCount(0);
    await expect(page.getByText('Sala · Decor Interiores')).toHaveCount(0);
  });
});
