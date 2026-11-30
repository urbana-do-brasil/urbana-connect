import { expect, test, type Page, type Route } from '@playwright/test';

const briefingBaseURL = process.env.PLAYWRIGHT_BRIEFING_FIXTURE_URL ?? 'http://127.0.0.1:4174';
const liveRun = process.env.PLAYWRIGHT_BASE_URL !== undefined;

function emptyState() {
  return {
    briefingId: 'briefing-1',
    serviceType: 'DECOR_INTERIORES',
    serviceName: 'Decor Interiores',
    status: 'DRAFT',
    submittedAt: null,
    reviewedAt: null,
    missingItems: [] as string[],
    correctionFields: [] as string[],
    revision: 0,
    readyForScheduling: false,
    draft: {
      environmentName: '',
      widthMeters: null,
      lengthMeters: null,
      ceilingMeters: null,
      notes: '',
      updatedAt: null,
    },
    attachments: [] as Array<Record<string, unknown>>,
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

async function mobilePage(page: Page, api: (route: Route) => Promise<void>) {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.route('**/briefing/*/api/**', api);
}

test.describe('briefing privado no celular', () => {
  test.skip(liveRun, 'fixture local do briefing não roda no modo live');

  test('renderiza a ficha oficial e segue o caminho condicional de Fachada', async ({ page }) => {
    const form = {
      version: 'decor-fachada@test',
      title: 'Fachada',
      theme: {
        accentColor: '#7e22ba',
        backgroundColor: '#f2e9f8',
        coverPath: '/briefing-assets/forms/decor-fachada/capa.png',
      },
      sections: [
        {
          number: 6,
          title: 'Conheçendo o estilo',
          description: '',
          nextSection: 7,
          questions: [{
            id: 's6-q4',
            number: 4,
            type: 'SINGLE_CHOICE',
            label: 'Você deseja aplicar revestimento ou pintura?',
            description: '',
            required: true,
            options: [
              { label: 'Revestimento (Alta durabilidade e custo) 💰💰', nextSection: 8 },
              { label: 'Pintura (Versátil e durável) 💰', nextSection: 7 },
            ],
          }],
        },
        {
          number: 7,
          title: 'Pintura',
          description: '',
          nextSection: 9,
          questions: [{
            id: 's7-q1', number: 1, type: 'MULTIPLE_CHOICE', label: 'Quais padrões mais lhe agradam?',
            description: '', required: true, options: [{ label: 'Liso' }],
          }],
        },
        {
          number: 8,
          title: 'Revestimento',
          description: '',
          nextSection: 9,
          questions: [{
            id: 's8-q1', number: 1, type: 'MULTIPLE_CHOICE', label: 'Quais revestimentos mais lhe agradam?',
            description: '', required: true, options: [{ label: 'Revestimento 3D' }],
          }],
        },
        {
          number: 9,
          title: 'Plantas e Iluminação',
          description: '',
          nextSection: 10,
          questions: [{
            id: 's9-q1', number: 1, type: 'SINGLE_CHOICE', label: 'Você gostaria de ter plantas?',
            description: '', required: true, options: [{ label: 'Sim, plantas REAIS' }, { label: 'Não' }],
          }],
        },
      ],
    };
    const state = {
      ...emptyState(),
      serviceType: 'DECOR_FACHADA',
      serviceName: 'Decor Fachada',
      formVersion: form.version,
      answers: {},
      correctionQuestionIds: [] as string[],
    };

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      const path = new URL(route.request().url()).pathname;
      await fulfilJson(route, 200, path.endsWith('/form') ? form : state);
    });

    await page.goto(`${briefingBaseURL}/briefing/official-facade`);
    await expect(page.getByRole('heading', { name: 'Ficha oficial · Decor Fachada' })).toBeVisible();
    await expect(page.locator('img[src$="/decor-fachada/capa.png"]')).toBeVisible();
    await page.getByLabel(/Revestimento \(Alta durabilidade/).check();
    await expect(page.getByText('Quais revestimentos mais lhe agradam?')).toBeVisible();
    await expect(page.getByText('Quais padrões mais lhe agradam?')).toBeHidden();
    expect(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth)).toBeLessThanOrEqual(1);
  });

  test('link encaminhado só oferece a prova pelo WhatsApp e não mostra rascunho', async ({ page }) => {
    await mobilePage(page, async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (path.endsWith('/verification')) {
        await fulfilJson(route, 200, {
          code: 'BRF-ABC234-XYZ567',
          maskedPhone: '•••• 9999',
          expiresAt: '2026-11-19T12:10:00Z',
        });
        return;
      }
      await fulfilJson(route, 401, { error: 'WHATSAPP_VERIFICATION_REQUIRED' });
    });

    await page.goto(`${briefingBaseURL}/briefing/forwarded-token`);

    await expect(page.getByRole('heading', { name: 'Confirme seu WhatsApp' })).toBeVisible();
    await expect(page.getByText('BRF-ABC234-XYZ567')).toBeVisible();
    await expect(page.getByText('•••• 9999')).toBeVisible();
    await expect(page.locator('#draft-form')).toBeHidden();
    await expect(page.getByText('Sobre o ambiente')).toBeHidden();

    const directFile = await page.request.get(
      `${briefingBaseURL}/briefing/forwarded-token/api/files/not-authorized`,
    );
    // The fixture routes only the browser UI. The API guard is proved by the
    // Spring integration test; here the important observable is that the page
    // never exposes the draft from a forwarded locator alone.
    expect([401, 404]).toContain(directFile.status());
  });

  test('salva respostas, medidas e foto, retoma e envia deliberadamente para revisão', async ({ page }) => {
    let state = emptyState();

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (path.endsWith('/verification')) {
        await fulfilJson(route, 200, {
          code: 'BRF-ABC234-XYZ567',
          maskedPhone: '•••• 9999',
          expiresAt: '2026-11-19T12:10:00Z',
        });
        return;
      }
      if (request.method() === 'PUT' && path.endsWith('/draft')) {
        const body = request.postDataJSON() as {
          environmentName: string;
          widthMeters: number;
          lengthMeters: number;
          ceilingMeters: number | null;
          notes: string;
        };
        state = {
          ...state,
          draft: {
            ...body,
            updatedAt: '2026-11-19T12:03:00Z',
          },
        };
        await fulfilJson(route, 200, state);
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/files')) {
        const attachment = {
          id: 'file-1',
          kind: 'PHOTO',
          contentType: 'image/jpeg',
          size: 128,
          url: '/briefing/resume-token/api/files/file-1',
        };
        state = { ...state, attachments: [...state.attachments, attachment] };
        await fulfilJson(route, 201, attachment);
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/submission')) {
        state = {
          ...state,
          status: 'AWAITING_REVIEW',
          submittedAt: '2026-11-19T12:04:00Z',
          revision: 1,
        };
        await fulfilJson(route, 200, state);
        return;
      }
      await fulfilJson(route, 200, state);
    });

    await page.goto(`${briefingBaseURL}/briefing/resume-token`);

    await expect(page.getByRole('heading', { name: 'Briefing privado' })).toBeVisible();
    await page.getByLabel('Ambiente', { exact: true }).fill('Sala');
    await page.getByLabel('Largura (m)').fill('3.5');
    await page.getByLabel('Comprimento (m)').fill('4.2');
    await page.getByLabel('Pé-direito (m)').fill('2.7');
    await page.getByLabel('Observações').fill('A porta fica à direita da janela.');
    await page.getByRole('button', { name: 'Salvar rascunho' }).click();
    await expect(page.getByText(/Rascunho salvo/)).toBeVisible();

    await page.locator('#photo-input').setInputFiles({
      name: 'sala.jpg',
      mimeType: 'image/jpeg',
      buffer: Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46]),
    });
    await page.getByRole('button', { name: 'Enviar fotos' }).click();
    await expect(page.getByText('Foto 1')).toBeVisible();

    await page.reload();
    await expect(page.getByLabel('Ambiente', { exact: true })).toHaveValue('Sala');
    await expect(page.getByLabel('Largura (m)')).toHaveValue('3.5');
    await expect(page.getByLabel('Comprimento (m)')).toHaveValue('4.2');
    await expect(page.getByLabel('Observações')).toHaveValue('A porta fica à direita da janela.');
    await expect(page.getByText('Foto 1')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Enviar para revisão' })).toBeVisible();
    await expect(page.getByText('Vídeo (opcional)')).toBeVisible();

    await page.getByRole('button', { name: 'Enviar para revisão' }).click();
    await expect(page.getByText('Aguardando revisão da arquiteta.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Enviar para revisão' })).toHaveCount(0);
    await expect(page.getByLabel('Ambiente', { exact: true })).toBeDisabled();

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(1);
  });

  test('corrige apenas os itens pedidos e reenvia para uma nova revisão', async ({ page }) => {
    let state = {
      ...emptyState(),
      status: 'CHANGES_REQUESTED',
      submittedAt: '2026-11-19T12:04:00Z',
      reviewedAt: '2026-11-19T12:05:00Z',
      revision: 1,
      missingItems: ['Confirme a largura da parede.', 'Envie um vídeo curto da janela.'],
      correctionFields: ['MEASUREMENTS', 'VIDEO'],
      draft: {
        environmentName: 'Sala',
        widthMeters: 3.5,
        lengthMeters: 4.2,
        ceilingMeters: 2.7,
        notes: 'A porta fica à direita da janela.',
        updatedAt: '2026-11-19T12:04:00Z',
      },
      attachments: [{
        id: 'file-photo',
        kind: 'PHOTO',
        contentType: 'image/jpeg',
        size: 128,
        url: '/briefing/correction-token/api/files/file-photo',
      }],
    };

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'PUT' && path.endsWith('/draft')) {
        const body = request.postDataJSON() as {
          environmentName: string;
          widthMeters: number;
          lengthMeters: number;
          ceilingMeters: number;
          notes: string;
        };
        expect(body.environmentName).toBe('Sala');
        expect(body.notes).toBe('A porta fica à direita da janela.');
        state = {
          ...state,
          draft: { ...body, updatedAt: '2026-11-19T12:06:00Z' },
        };
        await fulfilJson(route, 200, state);
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/files')) {
        expect(new URL(request.url()).searchParams.get('kind')).toBe('VIDEO');
        const video = {
          id: 'file-video',
          kind: 'VIDEO',
          contentType: 'video/mp4',
          size: 256,
          url: '/briefing/correction-token/api/files/file-video',
        };
        state = { ...state, attachments: [...state.attachments, video] };
        await fulfilJson(route, 201, video);
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/submission')) {
        state = {
          ...state,
          status: 'AWAITING_REVIEW',
          submittedAt: '2026-11-19T12:07:00Z',
          reviewedAt: null,
          revision: 2,
          missingItems: [],
          correctionFields: [],
        };
        await fulfilJson(route, 200, state);
        return;
      }
      await fulfilJson(route, 200, state);
    });

    await page.goto(`${briefingBaseURL}/briefing/correction-token`);

    await expect(page.getByText('Correções solicitadas')).toBeVisible();
    await expect(page.getByText('Confirme a largura da parede.')).toBeVisible();
    await expect(page.locator('#review-hint')).toContainText(/Atualize somente os itens indicados/);
    await expect(page.getByLabel('Ambiente', { exact: true })).toBeDisabled();
    await expect(page.getByLabel('Observações')).toBeDisabled();
    await expect(page.getByLabel('Largura (m)')).toBeEnabled();
    await expect(page.getByLabel(/Vídeo \(solicitado pela arquiteta\)/)).toBeEnabled();
    await expect(page.locator('#photo-input')).toBeDisabled();
    await expect(page.getByText('Vídeo (solicitado pela arquiteta)')).toBeVisible();

    await page.getByLabel('Largura (m)').fill('3.7');
    await page.getByRole('button', { name: 'Salvar correção' }).click();
    await expect(page.getByText(/Correção salva/)).toBeVisible();

    await page.locator('#video-input').setInputFiles({
      name: 'sala.mp4',
      mimeType: 'video/mp4',
      buffer: Buffer.from([0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x70, 0x34, 0x32]),
    });
    await page.getByRole('button', { name: 'Enviar vídeo' }).click();
    await expect(page.getByText('Vídeo 1')).toBeVisible();
    await expect(page.getByText('Foto 1')).toBeVisible();

    await page.getByRole('button', { name: 'Reenviar para revisão' }).click();
    await expect(page.getByText('Aguardando nova revisão da arquiteta.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Reenviar para revisão' })).toHaveCount(0);
    await expect(page.getByLabel('Largura (m)')).toBeDisabled();

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(1);
  });

  test('substitui somente o vídeo liberado quando o limite já está cheio', async ({ page }) => {
    let state = {
      ...emptyState(),
      status: 'CHANGES_REQUESTED',
      submittedAt: '2026-11-19T12:04:00Z',
      reviewedAt: '2026-11-19T12:05:00Z',
      revision: 1,
      missingItems: ['O vídeo está tremido; envie outro.'],
      correctionFields: ['VIDEO'],
      draft: {
        environmentName: 'Sala',
        widthMeters: 3.5,
        lengthMeters: 4.2,
        ceilingMeters: null,
        notes: 'A porta fica à direita da janela.',
        updatedAt: '2026-11-19T12:04:00Z',
      },
      attachments: [
        {
          id: 'file-photo',
          kind: 'PHOTO',
          contentType: 'image/jpeg',
          size: 128,
          url: '/briefing/replace-token/api/files/file-photo',
        },
        {
          id: 'file-video',
          kind: 'VIDEO',
          contentType: 'video/mp4',
          size: 256,
          url: '/briefing/replace-token/api/files/file-video',
        },
      ],
    };

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'PUT' && path.endsWith('/files/file-video')) {
        expect(request.postDataBuffer()?.length ?? 0).toBeGreaterThan(0);
        state = {
          ...state,
          attachments: state.attachments.map((attachment) => attachment.id === 'file-video'
            ? { ...attachment, size: 512 }
            : attachment),
        };
        await fulfilJson(route, 200, state.attachments[1]);
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/submission')) {
        state = {
          ...state,
          status: 'AWAITING_REVIEW',
          submittedAt: '2026-11-19T12:07:00Z',
          reviewedAt: null,
          revision: 2,
          missingItems: [],
          correctionFields: [],
        };
        await fulfilJson(route, 200, state);
        return;
      }
      await fulfilJson(route, 200, state);
    });

    await page.goto(`${briefingBaseURL}/briefing/replace-token`);

    await expect(page.getByRole('button', { name: 'Substituir vídeo 1' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Substituir foto 1' })).toHaveCount(0);

    await page.locator('input[data-replace-file-id="file-video"]').setInputFiles({
      name: 'sala-corrigido.mp4',
      mimeType: 'video/mp4',
      buffer: Buffer.from([0, 0, 0, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x70, 0x34, 0x32, 1]),
    });

    await expect(page.getByText('Arquivo substituído.')).toBeVisible();
    await expect(page.getByText('Vídeo 1')).toBeVisible();
    await expect(page.getByText('Foto 1')).toBeVisible();

    await page.getByRole('button', { name: 'Reenviar para revisão' }).click();
    await expect(page.getByText('Aguardando nova revisão da arquiteta.')).toBeVisible();
    await expect(page.getByRole('button', { name: 'Substituir vídeo 1' })).toHaveCount(0);

    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
    expect(overflow).toBeLessThanOrEqual(1);
  });

  test('mantém a correção bloqueada quando a revisão não liberou campos', async ({ page }) => {
    const state = {
      ...emptyState(),
      status: 'CHANGES_REQUESTED',
      submittedAt: '2026-11-19T12:04:00Z',
      reviewedAt: '2026-11-19T12:05:00Z',
      revision: 1,
      missingItems: ['Falta uma foto da parede oposta.'],
      correctionFields: [],
      draft: {
        environmentName: 'Sala',
        widthMeters: 3.5,
        lengthMeters: 4.2,
        ceilingMeters: null,
        notes: null,
        updatedAt: '2026-11-19T12:04:00Z',
      },
    };

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      await fulfilJson(route, 200, state);
    });

    await page.goto(`${briefingBaseURL}/briefing/legacy-correction-token`);

    await expect(page.getByText('Correções solicitadas')).toBeVisible();
    await expect(page.getByText(/A Urba precisa orientar quais itens podem ser corrigidos/)).toBeVisible();
    await expect(page.getByRole('button', { name: 'Reenviar para revisão' })).toHaveCount(0);
    await expect(page.getByRole('button', { name: /Substituir/ })).toHaveCount(0);
    await expect(page.getByLabel('Largura (m)')).toBeDisabled();
    await expect(page.locator('#photo-input')).toBeDisabled();
  });

  test('bloqueia o envio sem as medidas e fotos obrigatórias', async ({ page }) => {
    const state = emptyState();

    await page.setExtraHTTPHeaders({ 'x-briefing-fixture-verified': 'true' });
    await mobilePage(page, async (route) => {
      const request = route.request();
      const path = new URL(request.url()).pathname;
      if (request.method() === 'POST' && path.endsWith('/submission')) {
        await fulfilJson(route, 409, {
          error: 'BRIEFING_INCOMPLETE',
          missingItems: ['MEASUREMENTS', 'PHOTOS'],
        });
        return;
      }
      await fulfilJson(route, 200, state);
    });

    await page.goto(`${briefingBaseURL}/briefing/incomplete-token`);
    await page.getByRole('button', { name: 'Enviar para revisão' }).click();

    await expect(page.locator('#submit-status')).toContainText(/Informe a largura e o comprimento/);
    await expect(page.locator('#submit-status')).toContainText(/Envie pelo menos uma foto/);
    await expect(page.getByRole('button', { name: 'Enviar para revisão' })).toBeVisible();
    expect(await page.locator('#draft-form input').first().isEnabled()).toBe(true);
  });
});
