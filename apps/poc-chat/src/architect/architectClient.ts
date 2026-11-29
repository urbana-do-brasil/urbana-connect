import type {
  ArchitectApi,
  ArchitectBriefing,
  ArchitectDelivery,
  ArchitectQueue,
  ArchitectSchedulingQueue,
  CorrectionField,
  ReviewDecision,
} from './architectContracts';

type FetchImplementation = (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;

export class ArchitectApiError extends Error {
  readonly status: number;

  constructor(message: string, status: number) {
    super(message);
    this.name = 'ArchitectApiError';
    this.status = status;
  }
}

export class ArchitectClient implements ArchitectApi {
  private readonly token: string;
  private readonly fetchImpl: FetchImplementation;

  constructor(token: string, fetchImpl: FetchImplementation = (input, init) => fetch(input, init)) {
    this.token = token;
    this.fetchImpl = fetchImpl;
  }

  async queue(): Promise<ArchitectQueue> {
    const value = await this.request('/api/briefing/architect/queue');
    if (!isRecord(value) || !Array.isArray(value.items)) {
      throw new ArchitectApiError('A fila de revisão retornou um formato inválido.', 200);
    }
    return value as unknown as ArchitectQueue;
  }

  async schedulingQueue(): Promise<ArchitectSchedulingQueue> {
    const value = await this.request('/api/briefing/architect/scheduling/queue');
    if (!isRecord(value) || !Array.isArray(value.items)) {
      throw new ArchitectApiError('A fila de agendamento retornou um formato inválido.', 200);
    }
    return value as unknown as ArchitectSchedulingQueue;
  }

  async view(briefingId: string): Promise<ArchitectBriefing> {
    const value = await this.request(`/api/briefing/architect/${encodeURIComponent(briefingId)}`);
    if (!isRecord(value) || !isRecord(value.draft)) {
      throw new ArchitectApiError('O briefing retornou um formato inválido.', 200);
    }
    return value as unknown as ArchitectBriefing;
  }

  async review(briefingId: string, decision: ReviewDecision,
               missingItems: string[] = [],
               correctionFields: CorrectionField[] = [],
               correctionQuestionIds: string[] = []): Promise<ArchitectBriefing> {
    const body: Record<string, unknown> = { decision, missingItems, correctionFields };
    if (correctionQuestionIds.length > 0) {
      body.correctionQuestionIds = correctionQuestionIds;
    }
    const value = await this.request(
      `/api/briefing/architect/${encodeURIComponent(briefingId)}/review`,
      {
        method: 'POST',
        body: JSON.stringify(body),
      },
    );
    if (!isRecord(value) || !isRecord(value.draft)) {
      throw new ArchitectApiError('A revisão retornou um formato inválido.', 200);
    }
    return value as unknown as ArchitectBriefing;
  }

  async recordDelivery(briefingId: string, deliveryDate: string): Promise<ArchitectDelivery> {
    const value = await this.request(
      `/api/briefing/architect/${encodeURIComponent(briefingId)}/delivery`,
      {
        method: 'POST',
        body: JSON.stringify({ deliveryDate }),
      },
    );
    if (!isRecord(value) || typeof value.supportEndsOn !== 'string') {
      throw new ArchitectApiError('O registro de entrega retornou um formato inválido.', 200);
    }
    return value as unknown as ArchitectDelivery;
  }

  async file(briefingId: string, fileId: string): Promise<Blob> {
    let response: Response;
    try {
      response = await this.fetchImpl(
        `/api/briefing/architect/${encodeURIComponent(briefingId)}/files/${encodeURIComponent(fileId)}`,
        { headers: { Authorization: `Bearer ${this.token}` }, credentials: 'same-origin' },
      );
    } catch {
      throw new ArchitectApiError('Não foi possível alcançar o painel.', 0);
    }
    if (!response.ok) {
      throw new ArchitectApiError(this.errorMessage(response), response.status);
    }
    return response.blob();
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
      throw new ArchitectApiError('Não foi possível alcançar o painel.', 0);
    }
    if (!response.ok) {
      throw new ArchitectApiError(this.errorMessage(response), response.status);
    }
    try {
      return await response.json() as unknown;
    } catch {
      throw new ArchitectApiError('O painel retornou uma resposta inválida.', response.status);
    }
  }

  private errorMessage(response: Response): string {
    if (response.status === 401) {
      return 'Credencial da arquiteta inválida ou expirada.';
    }
    if (response.status === 404) {
      return 'Este briefing não está atribuído a esta arquiteta.';
    }
    if (response.status === 409) {
      return 'Este briefing não está mais aguardando revisão.';
    }
    return `O painel não concluiu a ação (HTTP ${response.status}).`;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}
