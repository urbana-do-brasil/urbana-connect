import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import ArchitectReviewApp from './ArchitectReviewApp';
import { ArchitectApiError } from './architectClient';
import type {
  ArchitectApi,
  ArchitectBriefing,
  ArchitectDelivery,
  ArchitectForm,
  ArchitectQueue,
  ArchitectSchedulingQueue,
  CorrectionField,
} from './architectContracts';

const form = (): ArchitectForm => ({
  serviceType: 'DECOR_INTERIORES',
  formKey: 'decor-interiores',
  version: 'decor-interiores@fixture',
  title: 'Decor',
  theme: {
    font: 'League Spartan',
    accentColor: '#7e22ba',
    backgroundColor: '#f2e9f8',
    coverPath: '/briefing-assets/forms/decor-interiores/capa.png',
  },
  sections: [{
    number: 6,
    title: 'Conheçendo o estilo',
    description: null,
    nextSection: 7,
    questions: [
      {
        id: 's6-q1',
        number: 1,
        type: 'MULTIPLE_CHOICE',
        label: 'Quais destes estilos mais lhe agradam?',
        description: null,
        required: true,
        options: [{
          label: 'Clássico', imagePath: null, imageWidth: null, imageHeight: null, nextSection: null,
        }],
        videoUrl: null,
        fileSpec: null,
      },
      {
        id: 's6-q2',
        number: 2,
        type: 'SINGLE_CHOICE',
        label: 'Você gosta de mistura de estilos?',
        description: null,
        required: true,
        options: [
          { label: 'Sim', imagePath: null, imageWidth: null, imageHeight: null, nextSection: null },
          { label: 'Não', imagePath: null, imageWidth: null, imageHeight: null, nextSection: null },
        ],
        videoUrl: null,
        fileSpec: null,
      },
    ],
  }],
});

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

const scheduling = (): ArchitectSchedulingQueue => ({
  items: [{
    id: 'handoff-1',
    briefingId: 'briefing-1',
    briefingRevision: 1,
    chargeId: 'charge-1',
    contractingUnitId: 'unit-1',
    serviceType: 'DECOR_INTERIORES',
    serviceName: 'Decor Interiores',
    environmentName: 'Sala',
    bookingUrl: 'https://calendar.app.google/fixture-booking',
    deliveryStatus: 'HANDOFF_READY',
    queuedAt: '2026-11-19T12:06:00Z',
    sentAt: '2026-11-19T12:07:00Z',
    handoffReadyAt: '2026-11-19T12:07:00Z',
    deliveryBlockedReason: null,
    lastAttemptAt: '2026-11-19T12:07:00Z',
    deliveryAttempts: 1,
    handoffReady: true,
  }],
  queuedCount: 0,
  handoffReadyCount: 1,
});

const briefing = (): ArchitectBriefing => ({
  briefingId: 'briefing-1',
  serviceType: 'DECOR_INTERIORES',
  serviceName: 'Decor Interiores',
  formVersion: 'decor-interiores@fixture',
  status: 'AWAITING_REVIEW',
  submittedAt: '2026-11-19T12:00:00Z',
  reviewedAt: null,
  reviewedBy: null,
  missingItems: [],
  correctionFields: [],
  correctionQuestionIds: [],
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
  answers: {
    's6-q1': ['Clássico', 'Moderno'],
    's6-q2': ['Sim'],
  },
  form: form(),
  attachments: [{
    id: 'file-1',
    kind: 'PHOTO',
    contentType: 'image/jpeg',
    size: 128,
    questionId: null,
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
  currentScheduling: ArchitectSchedulingQueue = scheduling();
  currentBriefing: ArchitectBriefing = briefing();
  failQueue: Error | null = null;
  failView: Error | null = null;
  failReview: Error | null = null;
  readonly views: string[] = [];
  readonly reviews: Array<{
    id: string;
    decision: string;
    missing: string[];
    correctionFields: CorrectionField[];
  }> = [];
  readonly files: Array<{ id: string; fileId: string }> = [];
  readonly reviewQuestions: string[][] = [];
  readonly deliveries: Array<{ id: string; deliveryDate: string }> = [];

  async queue(): Promise<ArchitectQueue> {
    if (this.failQueue !== null) throw this.failQueue;
    return this.currentQueue;
  }

  async schedulingQueue(): Promise<ArchitectSchedulingQueue> {
    return this.currentScheduling;
  }

  async view(briefingId: string): Promise<ArchitectBriefing> {
    if (this.failView !== null) throw this.failView;
    this.views.push(briefingId);
    return this.currentBriefing;
  }

  async review(briefingId: string, decision: 'APPROVED' | 'CHANGES_REQUESTED',
                 missingItems: string[] = [],
                 correctionFields: CorrectionField[] = [],
                 correctionQuestionIds: string[] = []): Promise<ArchitectBriefing> {
    if (this.failReview !== null) throw this.failReview;
    this.reviews.push({ id: briefingId, decision, missing: missingItems, correctionFields });
    this.reviewQuestions.push(correctionQuestionIds);
    this.currentQueue = { items: [], waitingCount: 0 };
    this.currentBriefing = {
      ...this.currentBriefing,
      status: decision,
      reviewedAt: '2026-11-19T12:05:00Z',
      reviewedBy: 'arch-demo',
      missingItems,
      correctionFields,
      correctionQuestionIds,
      readyForScheduling: decision === 'APPROVED',
    };
    return this.currentBriefing;
  }

  async file(briefingId: string, fileId: string): Promise<Blob> {
    this.files.push({ id: briefingId, fileId });
    return new Blob([new Uint8Array([0xff, 0xd8])]);
  }

  async recordDelivery(briefingId: string, deliveryDate: string): Promise<ArchitectDelivery> {
    this.deliveries.push({ id: briefingId, deliveryDate });
    return {
      briefingId,
      deliveryDate,
      supportEndsOn: '2027-02-19',
      retentionStatus: 'ACTIVE',
      duplicate: false,
    };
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
    expect(screen.getAllByText(/Sala · Decor Interiores/i).length).toBeGreaterThan(0);
  });

  it('mostra o contexto de agendamento da unidade aprovada sem criar reserva', async () => {
    const api = new FakeApi();
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token" />);

    expect(await screen.findByRole('heading', { name: /agendamentos/i })).toBeVisible();
    const schedulingRegion = screen.getByRole('region', { name: /agendamentos/i });
    expect(await within(schedulingRegion).findByText(/1 com contexto disponível/i)).toBeVisible();
    expect(within(schedulingRegion).getByText(/Sala · Decor Interiores/i)).toBeVisible();
    const booking = within(schedulingRegion).getByRole('link', { name: /abrir agenda/i });
    expect(booking).toHaveAttribute('href', 'https://calendar.app.google/fixture-booking');
    expect(booking).toHaveAttribute('target', '_blank');
    expect(screen.getByText(/a reserva é confirmada pelo google/i)).toBeVisible();
  });

  it('abre a unidade, confere materiais e arquivos privados e aprova', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    const open = vi.spyOn(window, 'open').mockImplementation(() => null);
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token" />);

    await user.click(await screen.findByRole('button', { name: /Sala · Decor Interiores/i }));
    await waitFor(() => expect(api.views).toEqual(['briefing-1']));

    expect(await screen.findByRole('heading', { name: /briefing — sala/i })).toBeVisible();
    expect(screen.getByText(/divulgação de fotos não autorizada/i)).toBeVisible();
    expect(screen.getByText('3.5 m')).toBeVisible();
    expect(screen.getByText('4.2 m')).toBeVisible();
    expect(screen.getByText('A porta fica à direita da janela.')).toBeVisible();
    expect(within(screen.getByRole('main')).getByRole('status')).toHaveTextContent(/aguardando revisão/i);

    await user.click(screen.getByRole('button', { name: /abrir foto 1/i }));
    await waitFor(() => expect(api.files).toEqual([{ id: 'briefing-1', fileId: 'file-1' }]));
    expect(open).toHaveBeenCalledWith('blob:briefing-file', '_blank', 'noopener');

    await user.click(screen.getByRole('button', { name: /aprovar materiais/i }));
    await waitFor(() => expect(api.reviews).toEqual([
      { id: 'briefing-1', decision: 'APPROVED', missing: [], correctionFields: [] },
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
    expect(await screen.findByRole('alert')).toHaveTextContent(/selecione ao menos um item editável/i);
    expect(api.reviews).toEqual([]);

    await user.click(screen.getByRole('checkbox', { name: 'Fotos' }));
    await user.click(screen.getByRole('checkbox', { name: 'Vídeo' }));
    await user.click(screen.getByRole('button', { name: /registrar pendências/i }));

    await waitFor(() => expect(api.reviews).toEqual([{
      id: 'briefing-1',
      decision: 'CHANGES_REQUESTED',
      missing: ['Falta foto da parede oposta.'],
      correctionFields: ['PHOTOS', 'VIDEO'],
    }]));
    expect(await screen.findByRole('heading', { name: /itens pendentes/i })).toBeVisible();
    expect(screen.getByText('Falta foto da parede oposta.')).toBeVisible();
    expect(screen.getByText(/correções solicitadas/i)).toBeVisible();
    expect(screen.getByText(/campos liberados: fotos, vídeo/i)).toBeVisible();
  });

  it('mostra as respostas oficiais e libera a correção de um item específico', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.currentBriefing.photoPublication = { authorized: true, termsVersion: 'fotos-2026-12-17' };
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token" />);

    await user.click(await screen.findByRole('button', { name: /Sala · Decor Interiores/i }));

    const answers = await screen.findByRole('region', { name: /respostas da ficha oficial/i });
    expect(screen.getByText(/cliente autorizou apenas fotos do ambiente/i)).toBeVisible();
    expect(screen.getByText(/incluída na autorização fotos-2026-12-17/i)).toBeVisible();
    expect(within(answers).getByText(/quais destes estilos mais lhe agradam/i)).toBeVisible();
    expect(within(answers).getByText('Clássico · Moderno')).toBeVisible();
    expect(within(answers).getByText(/você gosta de mistura de estilos/i)).toBeVisible();
    expect(within(answers).getByText('Sim')).toBeVisible();

    await user.type(screen.getByLabelText(/itens pendentes/i),
      'Confirme a mistura de estilos escolhida.');
    const release = within(answers).getAllByRole('checkbox', { name: /liberar correção deste item/i });
    await user.click(release[1]!);
    await user.click(screen.getByRole('button', { name: /registrar pendências/i }));

    await waitFor(() => expect(api.reviewQuestions).toEqual([['s6-q2']]));
    expect(api.reviews).toEqual([{
      id: 'briefing-1',
      decision: 'CHANGES_REQUESTED',
      missing: ['Confirme a mistura de estilos escolhida.'],
      correctionFields: ['FORM_ANSWERS'],
    }]);
    expect(await screen.findByText(/respostas liberadas: você gosta de mistura de estilos/i))
      .toBeVisible();
  });

  it('mostra que nenhum campo foi liberado em uma revisão só com texto', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.currentBriefing = {
      ...briefing(),
      status: 'CHANGES_REQUESTED',
      reviewedAt: '2026-11-19T12:05:00Z',
      reviewedBy: 'arch-demo',
      missingItems: ['Falta uma foto da parede oposta.'],
      correctionFields: [],
    };
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token"
      initialBriefingId="briefing-1" />);

    expect(await screen.findByRole('heading', { name: /itens pendentes/i })).toBeVisible();
    expect(screen.getByText(/nenhum campo foi liberado para correção/i)).toBeVisible();
    await user.click(screen.getByRole('button', { name: /atualizar fila/i }));
  });

  it('registra a data efetiva da entrega na unidade aprovada e mostra o fim da guarda', async () => {
    const user = userEvent.setup();
    const api = new FakeApi();
    api.currentBriefing = {
      ...briefing(),
      status: 'APPROVED',
      reviewedAt: '2026-11-19T12:05:00Z',
      reviewedBy: 'arch-demo',
      readyForScheduling: true,
    };
    render(<ArchitectReviewApp createApi={() => api} initialToken="arch-token"
      initialBriefingId="briefing-1" />);

    const input = await screen.findByLabelText(/data efetiva da entrega/i);
    fireEvent.change(input, { target: { value: '2026-11-19' } });
    await user.click(screen.getByRole('button', { name: /registrar entrega/i }));

    await waitFor(() => expect(api.deliveries).toEqual([
      { id: 'briefing-1', deliveryDate: '2026-11-19' },
    ]));
    expect(await screen.findByText(/fim da guarda do briefing: 19\/02\/2027/i)).toBeVisible();
    expect(screen.getByText(/entrega registrada em 19\/11\/2026/i)).toBeVisible();
    expect(screen.queryByLabelText(/data efetiva da entrega/i)).not.toBeInTheDocument();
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
