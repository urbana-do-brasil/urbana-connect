import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import OperatorPanelApp from './OperatorPanelApp';
import { OperatorApiError } from './operatorClient';
import type {
  OperatorApi,
  OperatorHistory,
  OperatorQueue,
  OperatorReceipt,
} from './operatorContracts';

const queueFixture = (status: 'WAITING' | 'ASSUMED', waitingCount = status === 'WAITING' ? 1 : 0): OperatorQueue => ({
  conversations: [{
    contactId: 'poc:ana',
    status,
    reason: 'dúvida técnica',
    serviceType: 'DECOR_INTERIORES',
    commercialStage: 'ICP',
    paymentStatus: 'NOT_STARTED',
    updatedAt: '2026-11-19T12:00:00Z',
    assumedAt: status === 'ASSUMED' ? '2026-11-19T12:01:00Z' : null,
  }],
  waitingCount,
});

const history = (status: 'WAITING' | 'ASSUMED'): OperatorHistory => ({
  contactId: 'poc:ana',
  ownership: 'HUMAN',
  status,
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
  messages: [{
    id: 'message-1',
    eventId: 'event-1',
    correlationId: 'corr-1',
    contactId: 'poc:ana',
    direction: 'INBOUND',
    senderType: 'CONTACT',
    type: 'TEXT',
    text: 'Preciso de uma ajuda com medidas.',
    createdAt: '2026-11-19T12:00:00Z',
  }],
});

class FakeApi implements OperatorApi {
  currentStatus: 'WAITING' | 'ASSUMED' = 'WAITING';
  closed = false;
  failSend: Error | null = null;
  readonly queueCalls: number[] = [];
  readonly assumed: string[] = [];
  readonly sent: Array<{ contactId: string; key: string; text: string }> = [];
  readonly returned: Array<{ contactId: string; key: string; expectedVersion: number }> = [];

  async queue(): Promise<OperatorQueue> {
    this.queueCalls.push(Date.now());
    return this.closed
      ? { conversations: [], waitingCount: 0 }
      : queueFixture(this.currentStatus);
  }

  async history(): Promise<OperatorHistory> {
    return history(this.currentStatus);
  }

  async assume(contactId: string): Promise<OperatorReceipt> {
    this.assumed.push(contactId);
    this.currentStatus = 'ASSUMED';
    return { contactId, status: 'ASSUMED', assumedAt: '2026-11-19T12:01:00Z', duplicate: false };
  }

  async send(contactId: string, idempotencyKey: string, text: string): Promise<OperatorReceipt> {
    if (this.failSend !== null) throw this.failSend;
    this.sent.push({ contactId, key: idempotencyKey, text });
    return { eventId: 'event-sent', status: 'SENT', duplicate: false, message: 'Mensagem enviada.' };
  }

  async returnToUrba(contactId: string, idempotencyKey: string, expectedVersion: number): Promise<OperatorReceipt> {
    this.returned.push({ contactId, key: idempotencyKey, expectedVersion });
    this.closed = true;
    return {
      resumeId: 'resume-1',
      status: 'COMPLETED',
      ownership: 'URBA',
      message: null,
      duplicate: false,
      customerMessage: null,
    };
  }
}

beforeEach(() => {
  sessionStorage.clear();
  vi.restoreAllMocks();
});

describe('painel da arquiteta', () => {
  it('pede o token antes de carregar qualquer histórico', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    const factory = vi.fn(() => api);
    render(<OperatorPanelApp createApi={factory} />);

    expect(screen.getByRole('heading', { name: /painel da arquiteta/i })).toBeVisible();
    expect(screen.queryByRole('heading', { name: /aguardando atendimento humano/i })).not.toBeInTheDocument();
    expect(factory).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText(/token do painel/i), 'segredo-local');
    await user.click(screen.getByRole('button', { name: /entrar no painel/i }));

    await waitFor(() => expect(factory).toHaveBeenCalledWith('segredo-local'));
    expect(await screen.findByRole('heading', { name: /aguardando atendimento humano/i })).toBeVisible();
    expect(screen.getByText('poc:ana')).toBeVisible();
  });

  it('mostra a janela fechada sem sinalizar uma resposta enviada', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.failSend = new OperatorApiError(
      'A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.', 409);
    render(<OperatorPanelApp createApi={() => api} initialToken="segredo-local" />);

    await user.click(await screen.findByRole('button', { name: /poc:ana/i }));
    await user.click(await screen.findByRole('button', { name: /assumir conversa/i }));
    await user.type(await screen.findByLabelText(/resposta da arquiteta/i), 'Oi');
    await user.click(screen.getByRole('button', { name: /enviar resposta/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/janela de atendimento do whatsapp expirou/i);
    expect(screen.queryByText(/resposta enviada/i)).not.toBeInTheDocument();
  });

  it('assume, responde e devolve a conversa pelo painel', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    render(<OperatorPanelApp createApi={() => api} initialToken="segredo-local" />);

    await user.click(await screen.findByRole('button', { name: /poc:ana/i }));
    expect(await screen.findByText('Preciso de uma ajuda com medidas.')).toBeVisible();
    expect(screen.getByRole('button', { name: /assumir conversa/i })).toBeVisible();

    await user.click(screen.getByRole('button', { name: /assumir conversa/i }));
    await waitFor(() => expect(api.assumed).toEqual(['poc:ana']));
    expect(await screen.findByText(/em atendimento humano/i)).toBeVisible();

    await user.type(screen.getByLabelText(/resposta da arquiteta/i), 'Vou verificar as medidas.');
    await user.click(screen.getByRole('button', { name: /enviar resposta/i }));

    await waitFor(() => expect(api.sent).toHaveLength(1));
    expect(api.sent[0]).toMatchObject({
      contactId: 'poc:ana',
      text: 'Vou verificar as medidas.',
    });
    expect(api.sent[0]?.key).toBeTruthy();

    await user.click(screen.getByRole('button', { name: /devolver à urba/i }));
    await waitFor(() => expect(api.returned).toHaveLength(1));
    expect(api.returned[0]).toMatchObject({ contactId: 'poc:ana', expectedVersion: 3 });
    expect(await screen.findByText(/nenhuma conversa aguardando/i)).toBeVisible();
  });
});
