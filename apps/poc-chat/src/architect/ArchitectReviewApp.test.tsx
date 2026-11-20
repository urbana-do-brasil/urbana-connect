import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import ArchitectReviewApp from './ArchitectReviewApp';
import { ArchitectApiError } from './architectClient';
import type {
  ArchitectApi,
  ArchitectBriefing,
  ArchitectQueue,
} from './architectContracts';

const queue = (): ArchitectQueue => ({
  items: [{
    briefingId: 'briefing-1',
    status: 'AWAITING_REVIEW',
    serviceType: 'DECOR_INTERIORES',
    serviceName: 'Decor Interiores',
    environmentName: 'Sala',
    submittedAt: '2026-11-19T12:00:00Z',
    revision: 1,
    photoCount: 1,
  }],
  waitingCount: 1,
});

const briefing = (): ArchitectBriefing => ({
  briefingId: 'briefing-1',
  serviceType: 'DECOR_INTERIORES',
  serviceName: 'Decor Interiores',
  status: 'AWAITING_REVIEW',
  submittedAt: '2026-11-19T12:00:00Z',
  reviewedAt: null,
  reviewedBy: null,
  missingItems: [],
  revision: 1,
  readyForScheduling: false,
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
});

class FakeApi implements ArchitectApi {
  currentQueue: ArchitectQueue = queue();
  currentBriefing: ArchitectBriefing = briefing();
  failQueue: Error | null = null;
  failView: Error | null = null;
  failReview: Error | null = null;
  readonly views: string[] = [];
  readonly reviews: Array<{ id: string; decision: string; missing: string[] }> = [];
  readonly files: Array<{ id: string; fileId: string }> = [];

  async queue(): Promise<ArchitectQueue> {
    if (this.failQueue !== null) throw this.failQueue;
    return this.currentQueue;
  }

  async view(briefingId: string): Promise<ArchitectBriefing> {
    if (this.failView !== null) throw this.failView;
    this.views.push(briefingId);
    return this.currentBriefing;
  }

  async review(briefingId: string, decision: 'APPROVED' | 'CHANGES_REQUESTED',
                 missingItems: string[] = []): Promise<ArchitectBriefing> {
    if (this.failReview !== null) throw this.failReview;
    this.reviews.push({ id: briefingId, decision, missing: missingItems });
    this.currentQueue = { items: [], waitingCount: 0 };
    this.currentBriefing = {
      ...this.currentBriefing,
      status: decision,
      reviewedAt: '2026-11-19T12:05:00Z',
      reviewedBy: 'arch-demo',
      missingItems,
      readyForScheduling: decision === 'APPROVED',
    };
    return this.currentBriefing;
  }

  async file(briefingId: string, fileId: string): Promise<Blob> {
    this.files.push({ id: briefingId, fileId });
    return new Blob([new Uint8Array([0xff, 0xd8])]);
  }
}

beforeEach(() => {
  sessionStorage.clear();
  vi.restoreAllMocks();
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    value: vi.fn(() => 'blob:briefing-file'),
  });
});

describe('painel de revisão de briefings', () => {
  it('pede a credencial antes de carregar a fila ou qualquer briefing', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    const factory = vi.fn(() => api);
    render(<ArchitectReviewApp createApi={factory} />);

    expect(screen.getByRole('heading', { name: /revisão de briefings/i })).toBeVisible();
    expect(screen.queryByRole('heading', { name: /aguardando revisão/i })).not.toBeInTheDocument();
    expect(factory).not.toHaveBeenCalled();

    await user.type(screen.getByLabelText(/credencial da arquiteta/i), 'arch-token');
    await user.click(screen.getByRole('button', { name: /entrar no painel/i }));

    await waitFor(() => expect(factory).toHaveBeenCalledWith('arch-token'));
    expect(await screen.findByRole('heading', { name: /aguardando revisão/i })).toBeVisible();
    expect(screen.getByText(/Sala · Decor Interiores/i)).toBeVisible();
  });

  it('abre a unidade, confere materiais e arquivos privados e aprova', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    const open = vi.spyOn(window, 'open').mockImplementation(() => null);
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token" />);

    await user.click(await screen.findByRole('button', { name: /Sala · Decor Interiores/i }));
    await waitFor(() => expect(api.views).toEqual(['briefing-1']));

    expect(await screen.findByRole('heading', { name: /briefing — sala/i })).toBeVisible();
    expect(screen.getByText('3.5 m')).toBeVisible();
    expect(screen.getByText('4.2 m')).toBeVisible();
    expect(screen.getByText('A porta fica à direita da janela.')).toBeVisible();
    expect(within(screen.getByRole('main')).getByRole('status')).toHaveTextContent(/aguardando revisão/i);

    await user.click(screen.getByRole('button', { name: /abrir foto 1/i }));
    await waitFor(() => expect(api.files).toEqual([{ id: 'briefing-1', fileId: 'file-1' }]));
    expect(open).toHaveBeenCalledWith('blob:briefing-file', '_blank', 'noopener');

    await user.click(screen.getByRole('button', { name: /aprovar materiais/i }));
    await waitFor(() => expect(api.reviews).toEqual([
      { id: 'briefing-1', decision: 'APPROVED', missing: [] },
    ]));
    expect(await screen.findByText(/saiu da fila de revisão/i)).toBeVisible();
    expect(screen.getByText(/nenhum briefing aguardando/i)).toBeVisible();
  });

  it('exige ao menos um item e registra as pendências da unidade', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token" />);

    await user.click(await screen.findByRole('button', { name: /Sala · Decor Interiores/i }));
    await user.click(await screen.findByRole('button', { name: /registrar pendências/i }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/liste ao menos um item/i);
    expect(api.reviews).toEqual([]);

    await user.type(screen.getByLabelText(/itens pendentes/i), 'Falta foto da parede oposta.');
    await user.click(screen.getByRole('button', { name: /registrar pendências/i }));

    await waitFor(() => expect(api.reviews).toEqual([{
      id: 'briefing-1',
      decision: 'CHANGES_REQUESTED',
      missing: ['Falta foto da parede oposta.'],
    }]));
    expect(await screen.findByRole('heading', { name: /itens pendentes/i })).toBeVisible();
    expect(screen.getByText('Falta foto da parede oposta.')).toBeVisible();
    expect(screen.getByText(/correções solicitadas/i)).toBeVisible();
  });

  it('abre diretamente a unidade do link interno e mantém os demais estados', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.currentBriefing = {
      ...briefing(),
      status: 'APPROVED',
      reviewedAt: '2026-11-19T12:05:00Z',
      reviewedBy: 'arch-demo',
      readyForScheduling: false,
      draft: { ...briefing().draft, ceilingMeters: null, notes: null },
    };
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token"
      initialBriefingId="briefing-1" />);

    await waitFor(() => expect(api.views).toEqual(['briefing-1']));
    expect(await within(screen.getByRole('main')).findByRole('status')).toHaveTextContent(/materiais aprovados/i);
    expect(screen.getByText('Não informado')).toBeTruthy();

    await user.click(screen.getByRole('button', { name: /atualizar fila/i }));
    expect(await screen.findByRole('button', { name: /Sala · Decor Interiores/i })).toBeVisible();
  });

  it('explica unidade não atribuída e limpa a credencial inválida', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.currentBriefing = briefing();
    api.failView = new ArchitectApiError('Este briefing não está atribuído a esta arquiteta.', 404);
    const { unmount } = render(
      <ArchitectReviewApp createApi={() => api} initialToken="arch-token" />,
    );

    await user.click(await screen.findByRole('button', { name: /Sala · Decor Interiores/i }));
    expect(await screen.findByRole('alert')).toHaveTextContent(/não está atribuído/i);
    unmount();

    const unauthorized = new FakeApi();
    unauthorized.failQueue = new ArchitectApiError('Credencial da arquiteta inválida ou expirada.', 401);
    render(<ArchitectReviewApp createApi={() => unauthorized} initialToken="expired" />);
    await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent(/credencial/i));
    expect(screen.queryByRole('heading', { name: /aguardando revisão/i })).not.toBeInTheDocument();
  });
});
