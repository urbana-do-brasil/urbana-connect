import { beforeEach, describe, expect, it, vi } from 'vitest';
import { OperatorClient } from './operatorClient';
import type { OperatorApiError } from './operatorClient';

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {
  status,
  headers: { 'Content-Type': 'application/json' },
});

beforeEach(() => {
  vi.restoreAllMocks();
});

describe('cliente do painel da arquiteta', () => {
  it('carrega a fila com o token de autorização', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({ conversations: [], waitingCount: 0 }));
    const client = new OperatorClient('segredo', fetchMock as unknown as typeof fetch);

    const queue = await client.queue();

    expect(queue.waitingCount).toBe(0);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/operator/conversations');
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer segredo');
  });

  it('codifica o contato e usa a chave de idempotência ao enviar', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({
      eventId: 'event-1', status: 'SENT', duplicate: false, message: 'Mensagem enviada.',
    }));
    const client = new OperatorClient('segredo', fetchMock as unknown as typeof fetch);

    await client.send('wa:abc', 'operator-1', 'Vou verificar.');

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/operator/conversations/wa%3Aabc/messages');
    expect(init.method).toBe('POST');
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('operator-1');
    expect(init.body).toBe(JSON.stringify({ text: 'Vou verificar.' }));
  });

  it('devolve a versão esperada ao retornar para a Urba', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({
      resumeId: 'resume-1', status: 'COMPLETED', ownership: 'URBA',
      message: null, duplicate: false, customerMessage: null,
    }));
    const client = new OperatorClient('segredo', fetchMock as unknown as typeof fetch);

    await client.returnToUrba('poc:ana', 'return-1', 7);

    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/operator/conversations/poc%3Aana/ownership/urba');
    expect((init.headers as Record<string, string>)['Idempotency-Key']).toBe('return-1');
    expect(init.body).toBe(JSON.stringify({ expectedVersion: 7 }));
  });

  it('exibe a mensagem do servidor quando a janela do WhatsApp está fechada', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({
      code: 'WINDOW_CLOSED',
      message: 'A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.',
    }, 409));
    const client = new OperatorClient('segredo', fetchMock as unknown as typeof fetch);

    await expect(client.send('wa:abc', 'operator-1', 'Oi')).rejects.toMatchObject({
      status: 409,
      message: 'A janela de atendimento do WhatsApp expirou. Nenhuma mensagem foi enviada.',
    } satisfies Partial<OperatorApiError>);
  });

  it('informa quando o token não autoriza o painel', async () => {
    const fetchMock = vi.fn().mockResolvedValue(json({}, 401));
    const client = new OperatorClient('errado', fetchMock as unknown as typeof fetch);

    await expect(client.queue()).rejects.toMatchObject({ status: 401 } satisfies Partial<OperatorApiError>);
  });
});
