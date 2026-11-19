import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { OperatorApiError, OperatorClient } from './operatorClient';
import type {
  OperatorApi,
  OperatorHistory,
  OperatorQueue,
  OperatorQueueItem,
} from './operatorContracts';

const TOKEN_KEY = 'urbana.operator.token';

interface OperatorPanelAppProps {
  createApi?: (token: string) => OperatorApi;
  initialToken?: string;
}

const defaultCreateApi = (token: string): OperatorApi => new OperatorClient(token);

export default function OperatorPanelApp({
  createApi = defaultCreateApi,
  initialToken,
}: OperatorPanelAppProps) {
  const [token, setToken] = useState(() => initialToken ?? sessionStorage.getItem(TOKEN_KEY) ?? '');
  const [draftToken, setDraftToken] = useState('');
  const [queue, setQueue] = useState<OperatorQueue | null>(null);
  const [history, setHistory] = useState<OperatorHistory | null>(null);
  const [selectedContactId, setSelectedContactId] = useState<string | null>(null);
  const [message, setMessage] = useState('');
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const factoryRef = useRef(createApi);
  const api = useMemo(() => (token.trim().length === 0 ? null : factoryRef.current(token)), [token]);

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
  }, [api]);

  const loadHistory = useCallback(async (contactId: string) => {
    if (api === null) return;
    setBusy('HISTORY');
    try {
      setHistory(await api.history(contactId));
      setError(null);
    } catch (failure) {
      setHistory(null);
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }, [api]);

  useEffect(() => {
    void refreshQueue();
  }, [refreshQueue]);

  function handleFailure(failure: unknown): void {
    setError(describe(failure));
    if (failure instanceof OperatorApiError && failure.status === 401) {
      sessionStorage.removeItem(TOKEN_KEY);
      setToken('');
      setQueue(null);
      setHistory(null);
      setSelectedContactId(null);
    }
  }

  function signIn(event: FormEvent<HTMLFormElement>): void {
    event.preventDefault();
    const value = draftToken.trim();
    if (value.length === 0) {
      setError('Informe o token do painel.');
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
    setHistory(null);
    setSelectedContactId(null);
    setNotice(null);
    setError(null);
  }

  async function open(item: OperatorQueueItem): Promise<void> {
    setSelectedContactId(item.contactId);
    setNotice(null);
    setMessage('');
    await loadHistory(item.contactId);
  }

  async function assume(): Promise<void> {
    if (api === null || history === null) return;
    setBusy('ASSUME');
    try {
      await api.assume(history.contactId);
      await loadHistory(history.contactId);
      await refreshQueue();
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  async function send(event: FormEvent<HTMLFormElement>): Promise<void> {
    event.preventDefault();
    if (api === null || history === null) return;
    const text = message.trim();
    if (text.length === 0) {
      setError('Escreva a resposta antes de enviar.');
      return;
    }
    setBusy('SEND');
    try {
      await api.send(history.contactId, idempotencyKey(), text);
      setMessage('');
      setNotice('Resposta enviada.');
      await loadHistory(history.contactId);
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  async function returnToUrba(): Promise<void> {
    if (api === null || history === null) return;
    setBusy('RETURN');
    try {
      const receipt = await api.returnToUrba(history.contactId, idempotencyKey(),
        history.conversation.version);
      if (receipt.ownership === 'URBA' || receipt.status === 'COMPLETED') {
        setHistory(null);
        setSelectedContactId(null);
        setNotice('Conversa devolvida à Urba.');
        await refreshQueue();
      } else {
        setError(receipt.message ?? 'A conversa permanece com a arquiteta.');
      }
    } catch (failure) {
      handleFailure(failure);
    } finally {
      setBusy(null);
    }
  }

  if (token.trim().length === 0) {
    return (
      <div className="operator-auth-shell">
        <section className="operator-auth" aria-label="Acesso ao painel">
          <p className="eyebrow">Urbana Connect</p>
          <h1>Painel da arquiteta</h1>
          <p>Acesso restrito à equipe autorizada. O histórico de clientes não é público.</p>
          <form onSubmit={signIn}>
            <label htmlFor="operator-token">Token do painel</label>
            <input
              id="operator-token"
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
          <h1>Painel da arquiteta</h1>
        </div>
        <button type="button" className="operator-secondary" onClick={signOut}>Sair</button>
      </header>

      <div className="operator-body">
        <aside className="operator-queue" aria-label="Fila de atendimento humano">
          <div className="operator-queue__heading">
            <h2>Aguardando atendimento humano</h2>
            <button type="button" className="operator-secondary" onClick={() => void refreshQueue()}
              disabled={busy !== null}>
              Atualizar fila
            </button>
          </div>
          <p className="operator-queue__count">
            {queue === null ? 'Carregando fila…' : `${queue.waitingCount} aguardando`}
          </p>
          {queue === null || queue.conversations.length === 0 ? (
            <p className="operator-empty">Nenhuma conversa aguardando atendimento humano.</p>
          ) : (
            <ul className="operator-queue__items">
              {queue.conversations.map((item) => (
                <li key={item.contactId}>
                  <button
                    type="button"
                    className="operator-queue__item"
                    aria-current={item.contactId === selectedContactId ? 'true' : undefined}
                    onClick={() => void open(item)}
                  >
                    <span className="operator-queue__contact">{item.contactId}</span>
                    <span className={`operator-status operator-status--${item.status.toLowerCase()}`}>
                      {item.status === 'WAITING' ? 'Aguardando' : 'Em atendimento'}
                    </span>
                    <span className="operator-queue__reason">{item.reason ?? 'Sem motivo informado'}</span>
                    <span className="operator-queue__context">
                      {item.serviceType ?? 'Serviço não informado'} · {item.commercialStage ?? 'Etapa não informada'}
                    </span>
                  </button>
                </li>
              ))}
            </ul>
          )}
        </aside>

        <main className="operator-conversation">
          {history === null ? (
            <section className="operator-placeholder" aria-label="Selecione uma conversa">
              <h2>Selecione uma conversa</h2>
              <p>Leia o histórico antes de assumir e responder pelo WhatsApp.</p>
            </section>
          ) : (
            <>
              <header className="operator-conversation__header">
                <div>
                  <h2>Conversa com {history.contactId}</h2>
                  <p role="status">
                    {history.status === 'WAITING'
                      ? 'Aguardando atendimento humano'
                      : 'Em atendimento humano'}
                  </p>
                </div>
                {history.status === 'WAITING' ? (
                  <button type="button" onClick={() => void assume()} disabled={busy !== null}>
                    Assumir conversa
                  </button>
                ) : (
                  <button type="button" className="operator-secondary"
                    onClick={() => void returnToUrba()} disabled={busy !== null}>
                    Devolver à Urba
                  </button>
                )}
              </header>

              <ol className="operator-messages" aria-label="Histórico da conversa">
                {history.messages.map((entry) => (
                  <li key={entry.id} className={`operator-message operator-message--${entry.senderType.toLowerCase()}`}>
                    <span className="operator-message__sender">{senderLabel(entry.senderType)}</span>
                    <p>{entry.text ?? '[Conteúdo não textual]'}</p>
                    <time dateTime={entry.createdAt}>{formatTime(entry.createdAt)}</time>
                  </li>
                ))}
              </ol>

              {history.status === 'ASSUMED' ? (
                <form className="operator-composer" onSubmit={(event) => void send(event)}>
                  <label htmlFor="operator-response">Resposta da arquiteta</label>
                  <textarea
                    id="operator-response"
                    rows={3}
                    value={message}
                    onChange={(event) => {
                      setMessage(event.target.value);
                      if (error !== null) setError(null);
                    }}
                    disabled={busy !== null}
                  />
                  <div className="operator-composer__actions">
                    <span>A resposta será enviada pelo WhatsApp para o mesmo contato.</span>
                    <button type="submit" disabled={busy !== null || message.trim().length === 0}>
                      Enviar resposta
                    </button>
                  </div>
                </form>
              ) : (
                <p className="operator-hint">Assuma a conversa para liberar a resposta humana.</p>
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

function senderLabel(sender: OperatorHistory['messages'][number]['senderType']): string {
  switch (sender) {
    case 'CONTACT':
      return 'Cliente';
    case 'URBA':
      return 'Urba';
    case 'HUMAN':
      return 'Arquiteta';
    default:
      return 'Sistema';
  }
}

function formatTime(value: string): string {
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime())
    ? ''
    : parsed.toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
}

function idempotencyKey(): string {
  return globalThis.crypto.randomUUID();
}

function describe(failure: unknown): string {
  if (failure instanceof OperatorApiError) {
    return failure.message;
  }
  return 'A ação não foi concluída. Tente novamente.';
}
