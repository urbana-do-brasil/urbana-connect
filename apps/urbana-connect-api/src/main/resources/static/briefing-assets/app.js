const token = decodeURIComponent(window.location.pathname.split('/').filter(Boolean).pop() ?? '');
const apiBase = `/briefing/${encodeURIComponent(token)}/api`;

const loading = document.getElementById('loading');
const content = document.getElementById('content');
const errorBox = document.getElementById('error');
const errorMessage = document.getElementById('error-message');
const form = document.getElementById('draft-form');
const saveStatus = document.getElementById('save-status');
const uploadStatus = document.getElementById('upload-status');
const attachmentList = document.getElementById('attachment-list');
const photoInput = document.getElementById('photo-input');
const videoInput = document.getElementById('video-input');
const uploadPhoto = document.getElementById('upload-photo');
const uploadVideo = document.getElementById('upload-video');
const saveButton = form.querySelector('button[type="submit"]');
const submitSection = document.getElementById('submit-section');
const submitTitle = document.getElementById('submit-title');
const submitHint = document.getElementById('submit-hint');
const submitButton = document.getElementById('submit-review');
const submitStatus = document.getElementById('submit-status');
const reviewBanner = document.getElementById('review-banner');
const reviewState = document.getElementById('review-state');
const reviewHint = document.getElementById('review-hint');
const missingList = document.getElementById('missing-list');
const mediaHint = document.getElementById('media-hint');
const videoLabel = document.getElementById('video-label');
const retryButton = document.getElementById('retry');

const MISSING_LABELS = {
  MEASUREMENTS: 'Informe a largura e o comprimento do ambiente.',
  PHOTOS: 'Envie pelo menos uma foto do ambiente.',
  VIDEO: 'A arquiteta pediu um vídeo do ambiente.',
};

const STATUS_MESSAGES = {
  AWAITING_REVIEW: 'Aguardando revisão da arquiteta.',
  APPROVED: 'Materiais aprovados pela arquiteta.',
  CHANGES_REQUESTED: 'Correções solicitadas pela arquiteta.',
};

const CONTENT_FIELDS = {
  environmentName: 'ENVIRONMENT_NAME',
  widthMeters: 'MEASUREMENTS',
  lengthMeters: 'MEASUREMENTS',
  ceilingMeters: 'MEASUREMENTS',
  notes: 'NOTES',
};

const CORRECTION_ONLY_FIELDS = new Set(['PHOTOS', 'VIDEO']);
const CONTENT_CORRECTION_FIELDS = new Set(['ENVIRONMENT_NAME', 'MEASUREMENTS', 'NOTES']);

let currentState = null;
let busy = false;

function showError(message) {
  loading.hidden = true;
  content.hidden = true;
  errorBox.hidden = false;
  errorMessage.textContent = message;
}

function setStatus(element, message, isError = false) {
  element.textContent = message;
  element.dataset.error = isError ? 'true' : 'false';
}

function numberOrNull(value) {
  if (value === null || value === undefined || value === '') {
    return null;
  }
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : null;
}

function correctionFields() {
  const fields = currentState?.correctionFields;
  return Array.isArray(fields) ? fields : [];
}

function correctionAvailable() {
  return currentState?.status === 'CHANGES_REQUESTED' && correctionFields().length > 0;
}

function allows(field) {
  if (currentState?.status === 'DRAFT') {
    return true;
  }
  return correctionAvailable() && correctionFields().includes(field);
}

function canReplace(kind) {
  return correctionAvailable() && allows(kind === 'PHOTO' ? 'PHOTOS' : 'VIDEO');
}

function renderAttachments(attachments) {
  attachmentList.replaceChildren();
  const counts = { PHOTO: 0, VIDEO: 0 };
  attachments.forEach((attachment) => {
    counts[attachment.kind] = (counts[attachment.kind] ?? 0) + 1;
    const item = document.createElement('li');
    const label = document.createElement('span');
    label.textContent = `${attachment.kind === 'PHOTO' ? 'Foto' : 'Vídeo'} ${counts[attachment.kind]}`;
    const actions = document.createElement('div');
    actions.className = 'attachment-actions';
    const link = document.createElement('a');
    link.href = attachment.url;
    link.target = '_blank';
    link.rel = 'noopener';
    link.textContent = 'Abrir';
    actions.append(link);
    if (canReplace(attachment.kind)) {
      const input = document.createElement('input');
      input.type = 'file';
      input.hidden = true;
      input.dataset.replaceFileId = attachment.id;
      input.accept = attachment.kind === 'PHOTO'
        ? 'image/jpeg,image/png,image/webp' : 'video/mp4,video/quicktime,video/webm';
      input.addEventListener('change', () => {
        const file = input.files?.[0];
        if (file) {
          void replaceAttachment(attachment.id, file, input);
        }
      });
      const replaceButton = document.createElement('button');
      replaceButton.type = 'button';
      replaceButton.className = 'button button-secondary button-small';
      replaceButton.dataset.replaceKind = attachment.kind === 'PHOTO' ? 'PHOTOS' : 'VIDEO';
      replaceButton.textContent = 'Substituir';
      replaceButton.setAttribute('aria-label',
        `Substituir ${attachment.kind === 'PHOTO' ? 'foto' : 'vídeo'} ${counts[attachment.kind]}`);
      replaceButton.addEventListener('click', () => input.click());
      actions.append(input, replaceButton);
    }
    item.append(label, actions);
    attachmentList.append(item);
  });
}

function applyEditing() {
  const status = currentState?.status ?? 'DRAFT';
  const correction = status === 'CHANGES_REQUESTED';
  for (const [name, field] of Object.entries(CONTENT_FIELDS)) {
    const element = form.elements.namedItem(name);
    if (element) {
      element.disabled = !allows(field);
    }
  }
  const contentEditable = status === 'DRAFT'
    || (correctionAvailable()
      && [...CONTENT_CORRECTION_FIELDS].some((field) => correctionFields().includes(field)));

  photoInput.disabled = !allows('PHOTOS');
  videoInput.disabled = !allows('VIDEO');
  uploadPhoto.disabled = !allows('PHOTOS') || busy;
  uploadVideo.disabled = !allows('VIDEO') || busy;
  for (const button of attachmentList.querySelectorAll('[data-replace-kind]')) {
    button.disabled = busy || !allows(button.dataset.replaceKind);
  }
  saveButton.disabled = !contentEditable || busy;
  submitButton.disabled = !(status === 'DRAFT' || correctionAvailable()) || busy;
  saveButton.textContent = correction ? 'Salvar correção' : 'Salvar rascunho';
  submitButton.textContent = correction ? 'Reenviar para revisão' : 'Enviar para revisão';
  submitSection.hidden = !(status === 'DRAFT' || correctionAvailable());
  submitTitle.textContent = correction ? 'Reenviar para revisão' : 'Enviar para revisão';
  submitHint.textContent = correction
    ? 'Atualize somente os itens indicados pela arquiteta e reenvie. A unidade volta para a fila de revisão.'
    : 'Confira as medidas e as fotos antes de enviar. Depois do envio, o briefing fica bloqueado para edição enquanto a arquiteta revisa.';
  mediaHint.textContent = correction
    ? 'Envie apenas os arquivos que a arquiteta pediu. Para trocar um arquivo errado, use Substituir no arquivo correspondente; os demais permanecem guardados.'
    : 'Envie pelo menos uma foto do ambiente. O vídeo é opcional neste primeiro envio.';
  videoLabel.textContent = allows('VIDEO') && correction ? 'Vídeo (solicitado pela arquiteta)' : 'Vídeo (opcional)';
}

function renderReview(state) {
  const status = state.status ?? 'DRAFT';
  const missingItems = Array.isArray(state.missingItems) ? state.missingItems : [];
  document.body.dataset.briefingStatus = status;
  reviewBanner.hidden = status === 'DRAFT';
  missingList.hidden = missingItems.length === 0;
  missingList.replaceChildren();
  missingItems.forEach((code) => {
    const item = document.createElement('li');
    item.textContent = MISSING_LABELS[code] ?? code;
    missingList.append(item);
  });
  if (status === 'DRAFT') {
    reviewState.textContent = '';
    reviewHint.textContent = '';
    return;
  }
  reviewState.textContent = status === 'AWAITING_REVIEW' && (state.revision ?? 0) > 1
    ? 'Aguardando nova revisão da arquiteta.'
    : STATUS_MESSAGES[status] ?? status;
  reviewHint.textContent = status === 'AWAITING_REVIEW'
    ? 'Você não precisa fazer nada agora. A arquiteta verá suas respostas e arquivos.'
    : status === 'APPROVED'
      ? 'A Urba dará o próximo passo para o agendamento.'
      : correctionAvailable()
        ? 'Atualize somente os itens indicados pela arquiteta e reenvie para revisão.'
        : 'A Urba precisa orientar quais itens podem ser corrigidos antes do reenvio.';
}

function render(state) {
  currentState = state;
  const draft = state.draft ?? {};
  form.elements.environmentName.value = draft.environmentName ?? '';
  form.elements.widthMeters.value = draft.widthMeters ?? '';
  form.elements.lengthMeters.value = draft.lengthMeters ?? '';
  form.elements.ceilingMeters.value = draft.ceilingMeters ?? '';
  form.elements.notes.value = draft.notes ?? '';
  renderAttachments(state.attachments ?? []);
  renderReview(state);
  applyEditing();
  loading.hidden = true;
  errorBox.hidden = true;
  content.hidden = false;
  if (draft.updatedAt) {
    const date = new Date(draft.updatedAt);
    const label = state.status === 'CHANGES_REQUESTED' ? 'Correção salva' : 'Rascunho salvo';
    setStatus(saveStatus, Number.isNaN(date.getTime())
      ? `${label}.`
      : `${label} às ${date.toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' })}.`);
  }
}

async function load() {
  try {
    const response = await fetch(`${apiBase}/session`, {
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (response.status === 401) {
      window.location.reload();
      return;
    }
    if (response.status === 423) {
      showError('O briefing está bloqueado até a confirmação integral do pagamento.');
      return;
    }
    if (!response.ok) {
      showError('Não foi possível carregar o briefing agora.');
      return;
    }
    render(await response.json());
  } catch {
    showError('Não foi possível conectar. Verifique sua internet e tente novamente.');
  }
}

async function refresh() {
  const response = await fetch(`${apiBase}/session`, {
    credentials: 'same-origin',
    cache: 'no-store',
  });
  if (!response.ok) {
    throw new Error('refresh failed');
  }
  render(await response.json());
}

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  busy = true;
  applyEditing();
  setStatus(saveStatus, 'Salvando…');
  try {
    const response = await fetch(`${apiBase}/draft`, {
      method: 'PUT',
      credentials: 'same-origin',
      cache: 'no-store',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        environmentName: form.elements.environmentName.value,
        widthMeters: numberOrNull(form.elements.widthMeters.value),
        lengthMeters: numberOrNull(form.elements.lengthMeters.value),
        ceilingMeters: numberOrNull(form.elements.ceilingMeters.value),
        notes: form.elements.notes.value,
      }),
    });
    if (response.status === 401) {
      window.location.reload();
      return;
    }
    if (response.status === 409) {
      const body = await response.json().catch(() => ({}));
      if (body.error === 'BRIEFING_LOCKED' || body.error === 'BRIEFING_CORRECTION_NOT_AVAILABLE'
        || body.error === 'BRIEFING_FIELD_NOT_REQUESTED') {
        await refresh();
        setStatus(saveStatus, body.error === 'BRIEFING_FIELD_NOT_REQUESTED'
          ? 'Só os itens pedidos pela arquiteta podem ser alterados.'
          : 'Este briefing não está mais disponível para edição.', true);
        return;
      }
    }
    if (!response.ok) {
      setStatus(saveStatus, 'Não foi possível salvar. Confira as medidas e tente novamente.', true);
      return;
    }
    render(await response.json());
    setStatus(saveStatus, currentState?.status === 'CHANGES_REQUESTED'
      ? 'Correção salva.' : 'Rascunho salvo.');
  } catch {
    setStatus(saveStatus, 'Não foi possível salvar agora. Tente novamente.', true);
  } finally {
    busy = false;
    applyEditing();
  }
});

async function upload(kind) {
  const input = kind === 'PHOTO' ? photoInput : videoInput;
  const button = kind === 'PHOTO' ? uploadPhoto : uploadVideo;
  const files = Array.from(input.files ?? []);
  if (files.length === 0) {
    setStatus(uploadStatus, kind === 'PHOTO' ? 'Escolha ao menos uma foto.' : 'Escolha um vídeo.', true);
    return;
  }
  busy = true;
  applyEditing();
  setStatus(uploadStatus, 'Enviando…');
  try {
    for (const file of files) {
      const body = new FormData();
      body.append('file', file);
      const response = await fetch(`${apiBase}/files?kind=${kind}`, {
        method: 'POST',
        credentials: 'same-origin',
        cache: 'no-store',
        body,
      });
      if (response.status === 401) {
        window.location.reload();
        return;
      }
      if (response.status === 409) {
        const error = await response.json().catch(() => ({}));
        await refresh();
        setStatus(uploadStatus, error.error === 'BRIEFING_FIELD_NOT_REQUESTED'
          ? 'A arquiteta não pediu esse tipo de arquivo.'
          : 'Este briefing não está mais disponível para edição.', true);
        return;
      }
      if (!response.ok) {
        setStatus(uploadStatus, 'Não foi possível enviar o arquivo. Confira o tipo e o tamanho.', true);
        return;
      }
    }
    input.value = '';
    await refresh();
    setStatus(uploadStatus, kind === 'PHOTO' ? 'Foto enviada.' : 'Vídeo enviado.');
  } catch {
    setStatus(uploadStatus, 'Não foi possível enviar agora. Tente novamente.', true);
  } finally {
    busy = false;
    applyEditing();
  }
}

async function replaceAttachment(fileId, file, input) {
  busy = true;
  applyEditing();
  setStatus(uploadStatus, 'Substituindo…');
  try {
    const body = new FormData();
    body.append('file', file);
    const response = await fetch(`${apiBase}/files/${encodeURIComponent(fileId)}`, {
      method: 'PUT',
      credentials: 'same-origin',
      cache: 'no-store',
      body,
    });
    if (response.status === 401) {
      window.location.reload();
      return;
    }
    if (response.status === 404) {
      await refresh();
      setStatus(uploadStatus, 'Este arquivo não está mais disponível. Recarregue o briefing.', true);
      return;
    }
    if (response.status === 409) {
      const error = await response.json().catch(() => ({}));
      await refresh();
      setStatus(uploadStatus, error.error === 'BRIEFING_FILE_CHANGED'
        ? 'O arquivo mudou em outra aba. Confira o briefing antes de substituir novamente.'
        : 'Este arquivo não pode mais ser substituído.', true);
      return;
    }
    if (response.status === 413) {
      setStatus(uploadStatus, 'O arquivo é maior do que o limite permitido.', true);
      return;
    }
    if (response.status === 415) {
      setStatus(uploadStatus, 'O tipo do arquivo não corresponde ao item que será substituído.', true);
      return;
    }
    if (!response.ok) {
      setStatus(uploadStatus, 'Não foi possível substituir o arquivo agora. Tente novamente.', true);
      return;
    }
    input.value = '';
    await refresh();
    setStatus(uploadStatus, 'Arquivo substituído.');
  } catch {
    setStatus(uploadStatus, 'Não foi possível substituir agora. Tente novamente.', true);
  } finally {
    busy = false;
    applyEditing();
  }
}

submitButton.addEventListener('click', async () => {
  busy = true;
  applyEditing();
  const resubmission = currentState?.status === 'CHANGES_REQUESTED';
  setStatus(submitStatus, resubmission ? 'Reenviando para revisão…' : 'Enviando para revisão…');
  try {
    const response = await fetch(`${apiBase}/submission`, {
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (response.status === 401) {
      window.location.reload();
      return;
    }
    const body = await response.json().catch(() => ({}));
    if (response.status === 409 && body.error === 'BRIEFING_INCOMPLETE') {
      const missing = Array.isArray(body.missingItems) ? body.missingItems : [];
      setStatus(submitStatus, missing.map((code) => MISSING_LABELS[code] ?? code).join(' '), true);
      return;
    }
    if (response.status === 409 && body.error === 'BRIEFING_CORRECTION_NOT_AVAILABLE') {
      await refresh();
      setStatus(submitStatus, 'A Urba precisa orientar quais itens podem ser corrigidos.', true);
      return;
    }
    if (response.status === 409 && body.error === 'BRIEFING_LOCKED') {
      await refresh();
      return;
    }
    if (!response.ok) {
      setStatus(submitStatus, 'Não foi possível enviar para revisão agora. Tente novamente.', true);
      return;
    }
    render(body);
    setStatus(submitStatus, resubmission
      ? 'Correção enviada para nova revisão.' : 'Briefing enviado para revisão.');
  } catch {
    setStatus(submitStatus, 'Não foi possível enviar agora. Tente novamente.', true);
  } finally {
    busy = false;
    applyEditing();
  }
});

uploadPhoto.addEventListener('click', () => void upload('PHOTO'));
uploadVideo.addEventListener('click', () => void upload('VIDEO'));
retryButton?.addEventListener('click', () => window.location.reload());

void load();
