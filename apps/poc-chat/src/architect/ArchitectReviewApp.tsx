import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { ArchitectApiError, ArchitectClient } from './architectClient';
import {
  CORRECTION_FIELD_OPTIONS,
  correctionFieldLabel,
  type ArchitectApi,
  type ArchitectBriefing,
  type ArchitectQueue,
  type ArchitectQueueItem,
  type ArchitectSchedulingItem,
  type ArchitectSchedulingQueue,
  type ArchitectFormQuestion,
  type CorrectionField,
  type ReviewDecision,
} from './architectContracts';

const TOKEN_KEY = 'urbana.architect.token';

interface ArchitectReviewAppProps {
  createApi?: (token: string) => ArchitectApi;
  initialToken?: string;
  initialBriefingId?: string;
}

const defaultCreateApi = (token: string): ArchitectApi => new ArchitectClient(token);

export default function ArchitectReviewApp({
  createApi = defaultCreateApi,
  initialToken,
  initialBriefingId,
}: ArchitectReviewAppProps) {
  const [token, setToken] = useState(() => initialToken ?? sessionStorage.getItem(TOKEN_KEY) ?? '');
  const [draftToken, setDraftToken] = useState('');
  const [queue, setQueue] = useState<ArchitectQueue | null>(null);
  const [scheduling, setScheduling] = useState<ArchitectSchedulingQueue | null>(null);
  const [schedulingUnavailable, setSchedulingUnavailable] = useState(false);
  const [briefing, setBriefing] = useState<ArchitectBriefing | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [missingText, setMissingText] = useState('');
  const [correctionFields, setCorrectionFields] = useState<CorrectionField[]>([]);
  const [correctionQuestions, setCorrectionQuestions] = useState<string[]>([]);
  const [deliveryDate, setDeliveryDate] = useState(todayDate);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const initialId = useRef(initialBriefingId ?? queryBriefingId());
  const initialOpened = useRef(false);
  const factoryRef = useRef(createApi);
  const api = useMemo(() => (token.trim().length === 0 ? null : factoryRef.current(token)), [token]);

  const handleFailure = useCallback((failure: unknown) => {
    setError(describe(failure));
    if (failure instanceof ArchitectApiError && failure.status === 401) {
      sessionStorage.removeItem(TOKEN_KEY);
      setToken('');
      setQueue(null);
      setBriefing(null);
      setSelectedId(null);
    }
  }, []);

  const refreshQueue = useCallback(async () => {
    if (api === null) return;
    setBusy('QUEUE');
    try {
      setQueue(await api.queue());
      setError(null);
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }, [api, handleFailure]);

  const refreshScheduling = useCallback(async () => {
    if (api === null) return;
    setBusy('SCHEDULING');
    try {
      setScheduling(await api.schedulingQueue());
      setSchedulingUnavailable(false);
    } catch (failure) {
      if (failure instanceof ArchitectApiError && failure.status === 404) {
        setScheduling(null);
        setSchedulingUnavailable(true);
      } else {
        handleFailure(failure);
      }
    } finally {
      setBusy(null);
    }
  }, [api, handleFailure]);

  const open = useCallback(async (briefingId: string) => {
    if (api === null) return;
    setSelectedId(briefingId);
    setBusy('VIEW');
    setNotice(null);
    setError(null);
    setCorrectionFields([]);
    setCorrectionQuestions([]);
    try {
      setBriefing(await api.view(briefingId));
    } catch (failure) {
      setBriefing(null);
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }, [api, handleFailure]);

  useEffect(() => {
    void refreshQueue();
  }, [refreshQueue]);

  useEffect(() => {
    void refreshScheduling();
  }, [refreshScheduling]);

  useEffect(() => {
    if (api === null || initialOpened.current || !initialId.current) return;
    initialOpened.current = true;
    void open(initialId.current);
  }, [api, open]);

  function signIn(event: FormEvent<HTMLFormElement>): void {
    event.preventDefault();
    const value = draftToken.trim();
    if (value.length === 0) {
      setError('Informe a credencial da arquiteta.');
      return;
    }
    sessionStorage.setItem(TOKEN_KEY, value);
    setError(null);
    setNotice(null);
    setToken(value);
  }

  function signOut(): void {
    sessionStorage.removeItem(TOKEN_KEY);
    setToken('');
    setDraftToken('');
    setQueue(null);
    setScheduling(null);
    setSchedulingUnavailable(false);
    setBriefing(null);
    setSelectedId(null);
    setNotice(null);
    setError(null);
  }

  async function decide(decision: ReviewDecision): Promise<void> {
    if (api === null || briefing === null) return;
    let missingItems: string[] = [];
    let releasedFields: CorrectionField[] = [];
    if (decision === 'CHANGES_REQUESTED') {
      missingItems = missingText.split('\n').map((item) => item.trim()).filter((item) => item.length > 0);
      if (missingItems.length === 0) {
        setError('Liste ao menos um item pendente antes de registrar.');
        return;
      }
      if (correctionFields.length === 0 && correctionQuestions.length === 0) {
        setError('Selecione ao menos um item editável para a correção.');
        return;
      }
      releasedFields = correctionQuestions.length > 0 && !correctionFields.includes('FORM_ANSWERS')
        ? [...correctionFields, 'FORM_ANSWERS']
        : correctionFields;
    }
    const releasedQuestions = decision === 'CHANGES_REQUESTED' ? correctionQuestions : [];
    setBusy(decision);
    try {
      const result = await api.review(briefing.briefingId, decision, missingItems,
        releasedFields, releasedQuestions);
      setBriefing(result);
      setMissingText('');
      setCorrectionFields([]);
      setCorrectionQuestions([]);
      setNotice(decision === 'APPROVED'
        ? 'Materiais aprovados. A unidade saiu da fila de revisão.'
        : 'Pendências registradas. A unidade saiu da fila até a correção.');
      setError(null);
      await refreshQueue();
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  async function registerDelivery(event: FormEvent<HTMLFormElement>): Promise<void> {
    event.preventDefault();
    if (api === null || briefing === null) return;
    if (deliveryDate.trim().length === 0) {
      setError('Informe a data efetiva da entrega.');
      return;
    }
    setBusy('DELIVERY');
    try {
      const result = await api.recordDelivery(briefing.briefingId, deliveryDate);
      setBriefing({
        ...briefing,
        deliveryDate: result.deliveryDate,
        supportEndsOn: result.supportEndsOn,
        retentionStatus: result.retentionStatus,
      });
      setNotice(`Entrega registrada. Fim da guarda do briefing: ${formatDate(result.supportEndsOn)}.`);
      setError(null);
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  async function openFile(fileId: string): Promise<void> {
    if (api === null || briefing === null) return;
    setBusy('FILE');
    try {
      const blob = await api.file(briefing.briefingId, fileId);
      const url = URL.createObjectURL(blob);
      window.open(url, '_blank', 'noopener');
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  if (token.trim().length === 0) {
    return (
      <div className="operator-auth-shell">
        <section className="operator-auth" aria-label="Acesso à revisão">
          <p className="eyebrow">Urbana Connect</p>
          <h1>Revisão de briefings</h1>
          <p>Acesso restrito à arquiteta responsável pela unidade. O link do cliente não abre este painel.</p>
          <form onSubmit={signIn}>
            <label htmlFor="architect-token">Credencial da arquiteta</label>
            <input
              id="architect-token"
              type="password"
              autoComplete="current-password"
              value={draftToken}
              onChange={(event) => {
                setDraftToken(event.target.value);
                if (error !== null) setError(null);
              }}
            />
            <button type="submit">Entrar no painel</button>
          </form>
          {error === null ? null : <p className="operator-error" role="alert">{error}</p>}
        </section>
      </div>
    );
  }

  return (
    <div className="operator-shell">
      <header className="operator-header">
        <div>
          <p className="eyebrow">Urbana Connect</p>
          <h1>Revisão de briefings</h1>
        </div>
        <button type="button" className="operator-secondary" onClick={signOut}>Sair</button>
      </header>

      <div className="operator-body">
        <aside className="operator-queue" aria-label="Fila Aguardando revisão">
          <div className="operator-queue__heading">
            <h2>Aguardando revisão</h2>
            <button type="button" className="operator-secondary" onClick={() => void refreshQueue()}
              disabled={busy !== null}>
              Atualizar fila
            </button>
          </div>
          <p className="operator-queue__count">
            {queue === null ? 'Carregando fila…' : `${queue.waitingCount} aguardando`}
          </p>
          {queue === null || queue.items.length === 0 ? (
            <p className="operator-empty">Nenhum briefing aguardando revisão.</p>
          ) : (
            <ul className="operator-queue__items">
              {queue.items.map((item) => (
                <li key={item.briefingId}>
                  <button
                    type="button"
                    className="operator-queue__item"
                    aria-current={item.briefingId === selectedId ? 'true' : undefined}
                    onClick={() => void open(item.briefingId)}
                  >
                    <span className="operator-queue__contact">{queueLabel(item)}</span>
                    <span className="operator-status operator-status--waiting">Aguardando revisão</span>
                    <span className="operator-queue__context">
                      {item.serviceName} · {item.photoCount} foto(s)
                    </span>
                  </button>
                </li>
              ))}
            </ul>
          )}

          <section className="operator-queue__scheduling" aria-label="Agendamentos">
            <div className="operator-queue__heading">
              <h2>Agendamentos</h2>
              <button type="button" className="operator-secondary"
                onClick={() => void refreshScheduling()} disabled={busy !== null}>
                Atualizar agendamentos
              </button>
            </div>
            {schedulingUnavailable ? (
              <p className="operator-empty">
                A fila de agendamento não está habilitada neste ambiente.
              </p>
            ) : scheduling === null ? (
              <p className="operator-empty">Carregando agendamentos…</p>
            ) : scheduling.items.length === 0 ? (
              <p className="operator-empty">Nenhuma unidade aprovada aguardando agendamento.</p>
            ) : (
              <>
                <p className="operator-queue__count">
                  {scheduling.handoffReadyCount} com contexto disponível · {scheduling.queuedCount} aguardando envio
                </p>
                <ul className="operator-queue__items">
                  {scheduling.items.map((item) => (
                    <li key={item.id}>
                      <div className="operator-queue__item">
                        <span className="operator-queue__contact">{queueLabel(item)}</span>
                        <span className={`operator-status ${schedulingStatusClass(item)}`}>
                          {schedulingStatusLabel(item)}
                        </span>
                        <span className="operator-queue__context">
                          {item.deliveryBlockedReason ?? `Revisão ${item.briefingRevision}`}
                        </span>
                        <a href={item.bookingUrl} target="_blank" rel="noreferrer">
                          Abrir agenda
                        </a>
                      </div>
                    </li>
                  ))}
                </ul>
                <p className="hint">
                  O link abre a agenda da arquiteta. A reserva é confirmada pelo Google;
                  o Urbana Connect não cria nem duplica o horário.
                </p>
              </>
            )}
          </section>
        </aside>

        <main className="operator-conversation">
          {briefing === null ? (
            <section className="operator-placeholder" aria-label="Selecione um briefing">
              <h2>Selecione um briefing</h2>
              <p>Abra a unidade certa para conferir medidas, respostas e arquivos.</p>
            </section>
          ) : (
            <>
              <header className="operator-conversation__header">
                <div>
                  <h2>Briefing — {briefing.draft.environmentName ?? briefing.serviceName}</h2>
                  <p role="status">{statusLabel(briefing)}</p>
                </div>
                {briefing.status === 'AWAITING_REVIEW' ? (
                  <button type="button" onClick={() => void decide('APPROVED')}
                    disabled={busy !== null}>
                    Aprovar materiais
                  </button>
                ) : null}
              </header>

              <dl className="briefing-details">
                <div><dt>Serviço</dt><dd>{briefing.serviceName}</dd></div>
                <div><dt>Enviado em</dt><dd>{formatDateTime(briefing.submittedAt)}</dd></div>
                <div><dt>Largura</dt><dd>{measure(briefing.draft.widthMeters)}</dd></div>
                <div><dt>Comprimento</dt><dd>{measure(briefing.draft.lengthMeters)}</dd></div>
                <div><dt>Pé-direito</dt><dd>{measure(briefing.draft.ceilingMeters)}</dd></div>
                <div><dt>Observações</dt><dd>{briefing.draft.notes ?? 'Sem observações.'}</dd></div>
              </dl>

              <section className="briefing-answers" aria-label="Respostas da ficha oficial">
                <h3>Respostas da ficha oficial</h3>
                <p className="hint">
                  {briefing.formVersion ?? 'Ficha anterior à versão com respostas por pergunta.'}
                </p>
                {(briefing.form?.sections ?? []).map((section) => {
                  const rows = section.questions.filter((question) => question.type !== 'VIDEO_GUIDANCE'
                    && (question.type === 'FILE_UPLOAD'
                      || question.required
                      || (briefing.answers[question.id]?.length ?? 0) > 0));
                  if (rows.length === 0) return null;
                  return (
                    <div key={section.number} className="briefing-answers__section">
                      <h4>{section.title}</h4>
                      <dl>
                        {rows.map((question) => (
                          <div key={question.id} className="briefing-answers__item">
                            <dt>{question.label}{question.required ? ' *' : ''}</dt>
                            <dd>{answerText(briefing, question)}</dd>
                            {briefing.status === 'AWAITING_REVIEW' ? (
                              <label className="briefing-review__field">
                                <input
                                  type="checkbox"
                                  checked={correctionQuestions.includes(question.id)}
                                  disabled={busy !== null}
                                  onChange={(event) => {
                                    setCorrectionQuestions((current) => event.target.checked
                                      ? [...current, question.id]
                                      : current.filter((id) => id !== question.id));
                                    if (error !== null) setError(null);
                                  }}
                                />
                                Liberar correção deste item
                              </label>
                            ) : null}
                          </div>
                        ))}
                      </dl>
                    </div>
                  );
                })}
              </section>

              <section className="briefing-files" aria-label="Arquivos do briefing">
                <h3>Arquivos privados</h3>
                <p>{briefing.photoPublication?.authorized
                  ? 'Cliente autorizou apenas fotos do ambiente, sem pessoas, endereço ou dados pessoais. Confira a autorização atual e a validação contratual antes de publicar.'
                  : 'Divulgação de fotos não autorizada.'}</p>
                {briefing.attachments.length === 0 ? (
                  <p className="operator-empty">Nenhum arquivo enviado.</p>
                ) : (
                  <ul>
                    {briefing.attachments.map((attachment, index) => (
                      <li key={attachment.id}>
                        <button type="button" className="operator-secondary"
                          onClick={() => void openFile(attachment.id)} disabled={busy !== null}>
                          Abrir {fileLabel(attachment.kind)} {index + 1}
                        </button>
                        {briefing.photoPublication?.authorized && attachment.kind === 'PHOTO'
                          && attachment.questionId === null && (
                            <span> Incluída na autorização {briefing.photoPublication.termsVersion}</span>
                          )}
                      </li>
                    ))}
                  </ul>
                )}
              </section>

              {briefing.status === 'AWAITING_REVIEW' ? (
                <section className="briefing-review" aria-label="Decisão da revisão">
                  <label htmlFor="missing-items">Itens pendentes (um por linha)</label>
                  <textarea
                    id="missing-items"
                    rows={4}
                    value={missingText}
                    onChange={(event) => {
                      setMissingText(event.target.value);
                      if (error !== null) setError(null);
                    }}
                    placeholder="Ex.: Falta uma foto da parede oposta."
                    disabled={busy !== null}
                  />
                  <fieldset className="briefing-review__fields" disabled={busy !== null}>
                    <legend>Itens que o cliente pode corrigir</legend>
                    <p className="hint">
                      Marque respostas específicas na ficha acima ou use os campos gerais abaixo.
                      Somente os itens marcados ficam editáveis; o restante do briefing e os
                      arquivos já enviados permanecem bloqueados.
                    </p>
                    {CORRECTION_FIELD_OPTIONS.map((option) => (
                      <label key={option.value} className="briefing-review__field">
                        <input
                          type="checkbox"
                          checked={correctionFields.includes(option.value)}
                          onChange={(event) => {
                            setCorrectionFields((current) => event.target.checked
                              ? [...current, option.value]
                              : current.filter((field) => field !== option.value));
                            if (error !== null) setError(null);
                          }}
                        />
                        {option.label}
                      </label>
                    ))}
                  </fieldset>
                  <button type="button" className="operator-secondary"
                    onClick={() => void decide('CHANGES_REQUESTED')} disabled={busy !== null}>
                    Registrar pendências
                  </button>
                </section>
              ) : (
                <section className="briefing-decision" aria-label="Resultado da revisão">
                  {briefing.status === 'CHANGES_REQUESTED' ? (
                    <>
                      <h3>Itens pendentes</h3>
                      <ul>
                        {briefing.missingItems.map((item) => <li key={item}>{item}</li>)}
                      </ul>
                      {briefing.correctionFields.length === 0
                        && (briefing.correctionQuestionIds ?? []).length === 0 ? (
                          <p>Nenhum campo foi liberado para correção.</p>
                        ) : (
                          <>
                            <p>
                              Campos liberados: {briefing.correctionFields
                                .map((field) => correctionFieldLabel(field)).join(', ')}.
                            </p>
                            {(briefing.correctionQuestionIds ?? []).length > 0 ? (
                              <p>
                                Respostas liberadas: {(briefing.correctionQuestionIds ?? [])
                                  .map((id) => questionLabel(briefing, id)).join('; ')}.
                              </p>
                            ) : null}
                          </>
                        )}
                    </>
                  ) : (
                    <>
                      <p>Materiais aprovados por {briefing.reviewedBy ?? 'arquiteta'}.</p>
                      {briefing.deliveryDate ? (
                        <p>
                          Entrega registrada em {formatDate(briefing.deliveryDate)}. Guarda do
                          briefing até {formatDate(briefing.supportEndsOn ?? null)}.
                        </p>
                      ) : (
                        <form className="briefing-delivery" onSubmit={(event) => void registerDelivery(event)}>
                          <label htmlFor="delivery-date">Data efetiva da entrega</label>
                          <p className="hint">
                            A guarda do briefing termina três meses após esta data. Registre apenas
                            depois de entregar o serviço.
                          </p>
                          <input
                            id="delivery-date"
                            type="date"
                            value={deliveryDate}
                            onChange={(event) => {
                              setDeliveryDate(event.target.value);
                              if (error !== null) setError(null);
                            }}
                            disabled={busy !== null}
                          />
                          <button type="submit" disabled={busy !== null}>
                            Registrar entrega
                          </button>
                        </form>
                      )}
                    </>
                  )}
                  <p>Revisado em {formatDateTime(briefing.reviewedAt)}.</p>
                </section>
              )}
            </>
          )}
          {notice === null ? null : <p className="operator-notice" role="status">{notice}</p>}
          {error === null ? null : <p className="operator-error" role="alert">{error}</p>}
        </main>
      </div>
    </div>
  );
}

function queueLabel(item: Pick<ArchitectQueueItem, 'serviceName' | 'environmentName'>): string {
  return item.environmentName === null
    ? item.serviceName
    : `${item.environmentName} · ${item.serviceName}`;
}

function schedulingStatusLabel(item: ArchitectSchedulingItem): string {
  switch (item.deliveryStatus) {
    case 'HANDOFF_READY':
      return 'Contexto disponível';
    case 'SENT':
      return 'Link enviado';
    case 'QUEUED':
      return 'Aguardando envio';
    default:
      return item.deliveryStatus;
  }
}

function schedulingStatusClass(item: ArchitectSchedulingItem): string {
  return item.handoffReady
    ? 'operator-status--ready'
    : 'operator-status--waiting';
}

function statusLabel(briefing: ArchitectBriefing): string {
  switch (briefing.status) {
    case 'AWAITING_REVIEW':
      return 'Aguardando revisão';
    case 'APPROVED':
      return 'Materiais aprovados';
    case 'CHANGES_REQUESTED':
      return 'Correções solicitadas';
    case 'DRAFT':
      return 'Rascunho';
    default:
      return briefing.status;
  }
}

function formatDateTime(value: string | null): string {
  if (value === null) return 'Não informado';
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime())
    ? 'Não informado'
    : parsed.toLocaleString('pt-BR', { dateStyle: 'short', timeStyle: 'short' });
}

function formatDate(value: string | null): string {
  if (value === null) return 'Não informado';
  const parsed = new Date(`${value}T00:00:00`);
  return Number.isNaN(parsed.getTime())
    ? 'Não informado'
    : parsed.toLocaleDateString('pt-BR', { dateStyle: 'short' });
}

function todayDate(): string {
  const now = new Date();
  const local = new Date(now.getTime() - now.getTimezoneOffset() * 60_000);
  return local.toISOString().slice(0, 10);
}

function measure(value: number | null): string {
  return value === null ? 'Não informado' : `${value} m`;
}

function answerText(briefing: ArchitectBriefing, question: ArchitectFormQuestion): string {
  if (question.type === 'FILE_UPLOAD') {
    const files = briefing.attachments.filter((attachment) => attachment.questionId === question.id);
    if (files.length === 0) {
      return question.required ? 'Sem arquivo enviado.' : 'Opcional, sem arquivo.';
    }
    return files.map((file) => fileLabel(file.kind)).join(', ');
  }
  const values = briefing.answers[question.id] ?? [];
  return values.length === 0 ? 'Sem resposta.' : values.join(' · ');
}

function fileLabel(kind: 'PHOTO' | 'VIDEO' | 'DOCUMENT'): string {
  switch (kind) {
    case 'PHOTO':
      return 'foto';
    case 'VIDEO':
      return 'vídeo';
    default:
      return 'PDF';
  }
}

function questionLabel(briefing: ArchitectBriefing, questionId: string): string {
  for (const section of briefing.form?.sections ?? []) {
    const question = section.questions.find((candidate) => candidate.id === questionId);
    if (question !== undefined) return question.label;
  }
  return questionId;
}

function queryBriefingId(): string | null {
  try {
    return new URLSearchParams(globalThis.location?.search ?? '').get('briefingId');
  } catch {
    return null;
  }
}

function describe(failure: unknown): string {
  if (failure instanceof ArchitectApiError) {
    return failure.message;
  }
  return 'Não foi possível concluir a ação. Tente novamente.';
}
