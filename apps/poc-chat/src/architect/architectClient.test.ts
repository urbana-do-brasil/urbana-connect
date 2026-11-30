import { describe, expect, it, vi } from 'vitest';

import { ArchitectApiError, ArchitectClient } from './architectClient';
import type { ArchitectBriefing, ArchitectQueue } from './architectContracts';

const queue: ArchitectQueue = {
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
};

const briefing: ArchitectBriefing = {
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
    notes: null,
    updatedAt: '2026-11-19T12:00:00Z',
  },
  answers: {},
  form: {
    serviceType: 'DECOR_INTERIORES',
    formKey: 'decor-interiores',
    version: 'decor-interiores@fixture',
    title: 'Decor',
    theme: {
      font: 'League Spartan',
      accentColor: '#7e22ba',
      backgroundColor: '#f2e9f8',
      coverPath: null,
    },
    sections: [],
  },
  attachments: [],
  requirements: {
    minPhotos: 1,
    maxPhotos: 5,
    maxVideos: 1,
    videoRequired: false,
    measurementsRequired: true,
  },
};

function jsonResponse(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('cliente de revisão da arquiteta', () => {
  it('carrega a fila e o briefing com a credencial própria', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const client = new ArchitectClient('arch-token', async (url, init) => {
      calls.push({ url: String(url), init });
      return String(url).endsWith('/queue') ? jsonResponse(queue) : jsonResponse(briefing);
    });

    expect(await client.queue()).toEqual(queue);
    expect(await client.view('briefing-1')).toEqual(briefing);
    expect(calls.map((call) => call.url)).toEqual([
      '/api/briefing/architect/queue',
      '/api/briefing/architect/briefing-1',
    ]);
    expect(calls[0]?.init?.headers).toMatchObject({ Authorization: 'Bearer arch-token' });
  });

  it('aprova ou registra pendências com o corpo esperado', async () => {
    const bodies: unknown[] = [];
    const client = new ArchitectClient('arch-token', async (_url, init) => {
      bodies.push(JSON.parse(String(init?.body)));
      return jsonResponse(briefing);
    });

    await client.review('briefing-1', 'APPROVED');
    await client.review('briefing-1', 'CHANGES_REQUESTED', ['Falta foto da parede oposta.'],
      ['PHOTOS', 'VIDEO']);
    await client.review('briefing-1', 'CHANGES_REQUESTED', ['Confirme o estilo.'],
      ['FORM_ANSWERS'], ['s6-q2']);

    expect(bodies).toEqual([
      { decision: 'APPROVED', missingItems: [], correctionFields: [] },
      {
        decision: 'CHANGES_REQUESTED',
        missingItems: ['Falta foto da parede oposta.'],
        correctionFields: ['PHOTOS', 'VIDEO'],
      },
      {
        decision: 'CHANGES_REQUESTED',
        missingItems: ['Confirme o estilo.'],
        correctionFields: ['FORM_ANSWERS'],
        correctionQuestionIds: ['s6-q2'],
      },
    ]);
  });

  it('registra a data efetiva da entrega com o corpo esperado', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const client = new ArchitectClient('arch-token', async (url, init) => {
      calls.push({ url: String(url), init });
      return jsonResponse({
        briefingId: 'briefing-1',
        deliveryDate: '2026-11-19',
        supportEndsOn: '2027-02-19',
        retentionStatus: 'ACTIVE',
        duplicate: false,
      });
    });

    const result = await client.recordDelivery('briefing-1', '2026-11-19');

    expect(result.supportEndsOn).toBe('2027-02-19');
    expect(calls[0]?.url).toBe('/api/briefing/architect/briefing-1/delivery');
    expect(JSON.parse(String(calls[0]?.init?.body))).toEqual({ deliveryDate: '2026-11-19' });
  });

  it('baixa arquivo privado com a credencial e sem cookie', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = [];
    const client = new ArchitectClient('arch-token', async (url, init) => {
      calls.push({ url: String(url), init });
      return new Response(new Uint8Array([0xff, 0xd8]), {
        status: 200, headers: { 'Content-Type': 'image/jpeg' },
      });
    });

    const blob = await client.file('briefing-1', 'file-1');

    expect(blob.type).toBe('image/jpeg');
    expect(calls[0]?.url).toBe('/api/briefing/architect/briefing-1/files/file-1');
    expect(calls[0]?.init).toMatchObject({
      credentials: 'same-origin',
      headers: { Authorization: 'Bearer arch-token' },
    });
  });

  it('informa credencial inválida, unidade não atribuída e conflito sem vazar corpo', async () => {
    const unauthorized = new ArchitectClient('bad', async () => jsonResponse({}, 401));
    await expect(unauthorized.queue()).rejects.toMatchObject({
      status: 401,
      message: expect.stringMatching(/credencial/i),
    });

    const forbidden = new ArchitectClient('other', async () => jsonResponse({}, 404));
    await expect(forbidden.view('briefing-1')).rejects.toMatchObject({
      status: 404,
      message: expect.stringMatching(/não está atribuído/i),
    });

    const conflict = new ArchitectClient('arch', async () => jsonResponse({}, 409));
    await expect(conflict.review('briefing-1', 'APPROVED')).rejects.toMatchObject({
      status: 409,
      message: expect.stringMatching(/não está mais aguardando/i),
    });
  });

  it('rejeita formatos inválidos e falha de rede', async () => {
    const invalidQueue = new ArchitectClient('arch', async () => jsonResponse({ items: 'nope' }));
    await expect(invalidQueue.queue()).rejects.toBeInstanceOf(ArchitectApiError);

    const invalidView = new ArchitectClient('arch', async () => jsonResponse({ draft: null }));
    await expect(invalidView.view('briefing-1')).rejects.toBeInstanceOf(ArchitectApiError);

    const invalidReview = new ArchitectClient('arch', async () => jsonResponse({}));
    await expect(invalidReview.review('briefing-1', 'APPROVED'))
      .rejects.toBeInstanceOf(ArchitectApiError);

    const broken = new ArchitectClient('arch', async () => new Response('not-json',
      { status: 200, headers: { 'Content-Type': 'application/json' } }));
    await expect(broken.queue()).rejects.toBeInstanceOf(ArchitectApiError);

    const offline = new ArchitectClient('arch', vi.fn(async () => {
      throw new Error('offline');
    }));
    await expect(offline.queue()).rejects.toMatchObject({ status: 0 });
  });
});
