import type {
  OperatorApi,
  OperatorHistory,
  OperatorQueue,
  OperatorReceipt,
} from './operatorContracts';

type FetchImplementation = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

export class OperatorApiError extends Error {
  readonly status: number;

  constructor(message: string, status: number) {
    super(message);
    this.name = 'OperatorApiError';
    this.status = status;
  }
}

export class OperatorClient implements OperatorApi {
  private readonly token: string;
  private readonly fetchImpl: FetchImplementation;

  constructor(token: string, fetchImpl: FetchImplementation = (input, init) => fetch(input, init)) {
    this.token = token;
    this.fetchImpl = fetchImpl;
  }

  async queue(): Promise<OperatorQueue> {
    const value = await this.request('/api/operator/conversations');
    if (!isRecord(value) || !Array.isArray(value.conversations)) {
      throw new OperatorApiError('A fila do painel retornou um formato inválido.', 200);
    }
    return value as unknown as OperatorQueue;
  }

  async history(contactId: string): Promise<OperatorHistory> {
    const value = await this.request(`/api/operator/conversations/${encodeURIComponent(contactId)}`);
    if (!isRecord(value) || !isRecord(value.conversation) || !Array.isArray(value.messages)) {
      throw new OperatorApiError('O histórico do painel retornou um formato inválido.', 200);
    }
    return value as unknown as OperatorHistory;
  }

  async assume(contactId: string): Promise<OperatorReceipt> {
    return this.receipt(`/api/operator/conversations/${encodeURIComponent(contactId)}/assume`, {
      method: 'POST',
    });
  }

  async send(contactId: string, idempotencyKey: string, text: string): Promise<OperatorReceipt> {
    return this.receipt(`/api/operator/conversations/${encodeURIComponent(contactId)}/messages`, {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify({ text }),
    });
  }

  async returnToUrba(contactId: string, idempotencyKey: string, expectedVersion: number): Promise<OperatorReceipt> {
    return this.receipt(`/api/operator/conversations/${encodeURIComponent(contactId)}/ownership/urba`, {
      method: 'POST',
      headers: { 'Idempotency-Key': idempotencyKey },
      body: JSON.stringify({ expectedVersion }),
    });
  }

  private async receipt(path: string, init: RequestInit): Promise<OperatorReceipt> {
    const value = await this.request(path, init);
    if (!isRecord(value) || typeof value.status !== 'string') {
      throw new OperatorApiError('O painel retornou um recibo inválido.', 200);
    }
    return value as unknown as OperatorReceipt;
  }

  private async request(path: string, init: RequestInit = {}): Promise<unknown> {
    const headers = {
      Accept: 'application/json',
      ...(init.body === undefined ? {} : { 'Content-Type': 'application/json' }),
      ...(init.headers as Record<string, string> | undefined),
      Authorization: `Bearer ${this.token}`,
    };
    let response: Response;
    try {
      response = await this.fetchImpl(path, { ...init, headers, credentials: 'same-origin' });
    } catch {
      throw new OperatorApiError('Não foi possível alcançar o painel.', 0);
    }
    if (!response.ok) {
      const fallback = response.status === 401
        ? 'Token do painel inválido ou expirado.'
        : `O painel não concluiu a ação (HTTP ${response.status}).`;
      let message = fallback;
      try {
        const value = await response.json() as unknown;
        if (isRecord(value) && typeof value.message === 'string' && value.message.trim().length > 0) {
          message = value.message;
        }
      } catch {
        // Keep the status-based message when the error body is not JSON.
      }
      throw new OperatorApiError(message, response.status);
    }
    try {
      return await response.json() as unknown;
    } catch {
      throw new OperatorApiError('O painel retornou uma resposta inválida.', response.status);
    }
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}
