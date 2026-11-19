import { expect, test } from '@playwright/test';

type QueueItem = {
  contactId: string;
  status: 'WAITING' | 'ASSUMED';
  reason: string;
  serviceType: string;
  commercialStage: string;
  paymentStatus: string;
  updatedAt: string;
  assumedAt: string | null;
};

const HISTORY_TEXT = 'Preciso de uma ajuda com as medidas do quarto.';
const HUMAN_REPLY = 'Vou confirmar as medidas e volto por aqui.';

test.describe('painel autorizado da arquiteta', () => {
  test('usa token, assume, responde e devolve a conversa sem expor o contato ao cliente', async ({ page }) => {
    let status: 'WAITING' | 'ASSUMED' | 'RETURNED' = 'WAITING';
    let sentText = '';
    const queueItem = (): QueueItem => ({
      contactId: 'poc:ana',
      status: status === 'ASSUMED' ? 'ASSUMED' : 'WAITING',
      reason: 'dúvida técnica',
      serviceType: 'DECOR_INTERIORES',
      commercialStage: 'ICP',
      paymentStatus: 'NOT_STARTED',
      updatedAt: '2026-11-19T12:00:00Z',
      assumedAt: status === 'ASSUMED' ? '2026-11-19T12:01:00Z' : null,
    });

    await page.route('**/api/operator/**', async (route) => {
      const request = route.request();
      if (request.headers().authorization !== 'Bearer e2e-token') {
        await route.fulfill({ status: 401, contentType: 'application/json', body: '{}' });
        return;
      }
      const path = decodeURIComponent(new URL(request.url()).pathname);
      if (request.method() === 'GET' && path === '/api/operator/conversations') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            conversations: status === 'RETURNED' ? [] : [queueItem()],
            waitingCount: status === 'WAITING' ? 1 : 0,
          }),
        });
        return;
      }
      if (request.method() === 'GET' && path === '/api/operator/conversations/poc:ana') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            contactId: 'poc:ana',
            ownership: 'HUMAN',
            status: status === 'ASSUMED' ? 'ASSUMED' : 'WAITING',
            assumedAt: status === 'ASSUMED' ? '2026-11-19T12:01:00Z' : null,
            conversation: {
              id: 'conversation-1',
              contactId: 'poc:ana',
              mode: 'HUMAN',
              commercialStage: 'ICP',
              selectedService: 'DECOR_INTERIORES',
              termsStatus: 'NOT_PRESENTED',
              paymentStatus: 'NOT_STARTED',
              handoffReason: 'dúvida técnica',
              createdAt: '2026-11-19T11:59:00Z',
              updatedAt: '2026-11-19T12:00:00Z',
              version: 3,
            },
            messages: [
              {
                id: 'message-1',
                eventId: 'event-1',
                correlationId: 'corr-1',
                contactId: 'poc:ana',
                direction: 'INBOUND',
                senderType: 'CONTACT',
                type: 'TEXT',
                text: HISTORY_TEXT,
                createdAt: '2026-11-19T12:00:00Z',
              },
              ...(sentText === '' ? [] : [{
                id: 'message-human',
                eventId: 'event-human',
                correlationId: 'corr-human',
                contactId: 'poc:ana',
                direction: 'OUTBOUND',
                senderType: 'HUMAN',
                type: 'TEXT',
                text: sentText,
                createdAt: '2026-11-19T12:02:00Z',
              }]),
            ],
          }),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/assume')) {
        status = 'ASSUMED';
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ contactId: 'poc:ana', status: 'ASSUMED',
            assumedAt: '2026-11-19T12:01:00Z', duplicate: false }),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/messages')) {
        sentText = (request.postDataJSON() as { text: string }).text;
        expect(request.headers()['idempotency-key']).toBeTruthy();
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ eventId: 'event-human', status: 'SENT', duplicate: false,
            message: 'Mensagem enviada.' }),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/ownership/urba')) {
        status = 'RETURNED';
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ resumeId: 'resume-1', status: 'COMPLETED', ownership: 'URBA',
            message: null, duplicate: false, customerMessage: null }),
        });
        return;
      }
      await route.fulfill({ status: 404, contentType: 'application/json', body: '{}' });
    });

    await page.goto('/painel');
    await expect(page.getByRole('heading', { name: /painel da arquiteta/i })).toBeVisible();
    await page.getByLabel(/token do painel/i).fill('e2e-token');
    await page.getByRole('button', { name: /entrar no painel/i }).click();

    await expect(page.getByRole('heading', { name: /aguardando atendimento humano/i })).toBeVisible();
    await expect(page.getByRole('button', { name: /poc:ana/i })).toContainText('Aguardando');
    await page.getByRole('button', { name: /poc:ana/i }).click();

    await expect(page.getByText(HISTORY_TEXT)).toBeVisible();
    await expect(page.getByRole('status').filter({ hasText: /aguardando atendimento humano/i })).toBeVisible();
    await page.getByRole('button', { name: /assumir conversa/i }).click();
    await expect(page.getByRole('status').filter({ hasText: /em atendimento humano/i })).toBeVisible();

    await page.getByLabel(/resposta da arquiteta/i).fill(HUMAN_REPLY);
    await page.getByRole('button', { name: /enviar resposta/i }).click();
    await expect(page.getByText(HUMAN_REPLY)).toBeVisible();
    await expect(page.getByText(/resposta enviada/i)).toBeVisible();

    await page.getByRole('button', { name: /devolver à urba/i }).click();
    await expect(page.getByText(/nenhuma conversa aguardando/i)).toBeVisible();
    await expect(page.getByText(/conversa devolvida à urba/i)).toBeVisible();
    expect(sentText).toBe(HUMAN_REPLY);
  });

  test('informa a janela fechada sem sinalizar resposta enviada', async ({ page }) => {
    let assumed = false;
    await page.route('**/api/operator/**', async (route) => {
      const request = route.request();
      const path = decodeURIComponent(new URL(request.url()).pathname);
      if (request.method() === 'GET' && path === '/api/operator/conversations') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({ conversations: [{
            contactId: 'poc:ana', status: 'WAITING', reason: 'dúvida técnica',
            serviceType: 'DECOR_INTERIORES', commercialStage: 'ICP', paymentStatus: 'NOT_STARTED',
            updatedAt: '2026-11-19T12:00:00Z', assumedAt: null,
          }], waitingCount: 1 }),
        });
        return;
      }
      if (request.method() === 'GET' && path === '/api/operator/conversations/poc:ana') {
        await route.fulfill({
          status: 200,
          contentType: 'application/json',
          body: JSON.stringify({
            contactId: 'poc:ana', ownership: 'HUMAN', status: assumed ? 'ASSUMED' : 'WAITING',
            assumedAt: assumed ? '2026-11-19T12:01:00Z' : null,
            conversation: { version: 3, id: 'conversation-1' },
            messages: [{
              id: 'message-1', eventId: 'event-1', correlationId: 'corr-1', contactId: 'poc:ana',
              direction: 'INBOUND', senderType: 'CONTACT', type: 'TEXT',
              text: HISTORY_TEXT, createdAt: '2026-11-19T12:00:00Z',
            }],
          }),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/assume')) {
        assumed = true;
        await route.fulfill({
          status: 200, contentType: 'application/json',
          body: JSON.stringify({ contactId: 'poc:ana', status: 'ASSUMED',
            assumedAt: '2026-11-19T12:01:00Z', duplicate: false }),
        });
        return;
      }
      if (request.method() === 'POST' && path.endsWith('/messages')) {
        await route.fulfill({
          status: 409,
          contentType: 'application/json',
          body: JSON.stringify({
            code: 'WINDOW_CLOSED',
            message: 'A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.',
          }),
        });
        return;
      }
      await route.fulfill({ status: 404, contentType: 'application/json', body: '{}' });
    });

    await page.goto('/painel');
    await page.getByLabel(/token do painel/i).fill('e2e-token');
    await page.getByRole('button', { name: /entrar no painel/i }).click();
    await page.getByRole('button', { name: /poc:ana/i }).click();
    await page.getByRole('button', { name: /assumir conversa/i }).click();
    await page.getByLabel(/resposta da arquiteta/i).fill(HUMAN_REPLY);
    await page.getByRole('button', { name: /enviar resposta/i }).click();

    await expect(page.getByRole('alert')).toContainText(/janela de atendimento do whatsapp expirou/i);
    await expect(page.getByText(/resposta enviada/i)).toHaveCount(0);
  });

  test('recusa token inválido antes de mostrar fila ou histórico', async ({ page }) => {
    await page.route('**/api/operator/**', async (route) => {
      await route.fulfill({ status: 401, contentType: 'application/json', body: '{}' });
    });

    await page.goto('/painel');
    await page.getByLabel(/token do painel/i).fill('token-invalido');
    await page.getByRole('button', { name: /entrar no painel/i }).click();

    await expect(page.getByRole('alert')).toContainText(/token do painel inválido/i);
    await expect(page.getByRole('heading', { name: /aguardando atendimento humano/i })).toHaveCount(0);
    await expect(page.getByText(HISTORY_TEXT)).toHaveCount(0);
  });
});
