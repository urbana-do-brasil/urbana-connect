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
const submitButton = document.getElementById('submit-review');
const submitStatus = document.getElementById('submit-status');
const reviewBanner = document.getElementById('review-banner');
const reviewState = document.getElementById('review-state');
const reviewHint = document.getElementById('review-hint');
const missingList = document.getElementById('missing-list');
const retryButton = document.getElementById('retry');

const MISSING_LABELS = {
  MEASUREMENTS: 'Informe a largura e o comprimento do ambiente.',
  PHOTOS: 'Envie pelo menos uma foto do ambiente.',
  VIDEO: 'A arquiteta pediu um vídeo do ambiente.',
};

const STATUS_MESSAGES = {
  AWAITING_REVIEW: 'Aguardando revisão da arquiteta.',
  APPROVED: 'Materiais aprovados pela arquiteta.',
  CHANGES_REQUESTED: 'A arquiteta indicou itens para corrigir.',
};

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

function renderAttachments(attachments) {
  attachmentList.replaceChildren();
  attachments.forEach((attachment, index) => {
    const item = document.createElement('li');
    const label = document.createElement('span');
    label.textContent = `${attachment.kind === 'PHOTO' ? 'Foto' : 'Vídeo'} ${index + 1}`;
    const link = document.createElement('a');
    link.href = attachment.url;
    link.target = '_blank';
    link.rel = 'noopener';
    link.textContent = 'Abrir';
    item.append(label, link);
    attachmentList.append(item);
  });
}

function setEditable(editable) {
  for (const element of form.elements) {
    element.disabled = !editable;
  }
  photoInput.disabled = !editable;
  videoInput.disabled = !editable;
  uploadPhoto.disabled = !editable;
  uploadVideo.disabled = !editable;
  saveButton.disabled = !editable;
  submitButton.disabled = !editable || submitButton.dataset.busy === 'true';
  submitSection.hidden = !editable;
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
  reviewState.textContent = STATUS_MESSAGES[status] ?? status;
  reviewHint.textContent = status === 'AWAITING_REVIEW'
    ? 'Você não precisa fazer nada agora. A arquiteta verá suas respostas e arquivos.'
    : status === 'APPROVED'
      ? 'A Urba dará o próximo passo para o agendamento.'
      : 'A correção dos itens será liberada em uma próxima etapa.';
}

function render(state) {
  const draft = state.draft ?? {};
  form.elements.environmentName.value = draft.environmentName ?? '';
  form.elements.widthMeters.value = draft.widthMeters ?? '';
  form.elements.lengthMeters.value = draft.lengthMeters ?? '';
  form.elements.ceilingMeters.value = draft.ceilingMeters ?? '';
  form.elements.notes.value = draft.notes ?? '';
  renderAttachments(state.attachments ?? []);
  renderReview(state);
  setEditable((state.status ?? 'DRAFT') === 'DRAFT');
  loading.hidden = true;
  errorBox.hidden = true;
  content.hidden = false;
  if (draft.updatedAt) {
    const date = new Date(draft.updatedAt);
    setStatus(saveStatus, Number.isNaN(date.getTime())
      ? 'Rascunho salvo.'
      : `Rascunho salvo às ${date.toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' })}.`);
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
  saveButton.disabled = true;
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
      if (body.error === 'BRIEFING_LOCKED') {
        await refresh();
        return;
      }
    }
    if (!response.ok) {
      setStatus(saveStatus, 'Não foi possível salvar. Confira as medidas e tente novamente.', true);
      return;
    }
    render(await response.json());
    setStatus(saveStatus, 'Rascunho salvo.');
  } catch {
    setStatus(saveStatus, 'Não foi possível salvar agora. Tente novamente.', true);
  } finally {
    saveButton.disabled = document.body.dataset.briefingStatus !== 'DRAFT';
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
  button.disabled = true;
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
        await refresh();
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
    button.disabled = document.body.dataset.briefingStatus !== 'DRAFT';
  }
}

submitButton.addEventListener('click', async () => {
  submitButton.dataset.busy = 'true';
  submitButton.disabled = true;
  setStatus(submitStatus, 'Enviando para revisão…');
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
    if (!response.ok) {
      setStatus(submitStatus, 'Não foi possível enviar para revisão agora. Tente novamente.', true);
      return;
    }
    render(body);
    setStatus(submitStatus, 'Briefing enviado para revisão.');
  } catch {
    setStatus(submitStatus, 'Não foi possível enviar agora. Tente novamente.', true);
  } finally {
    submitButton.dataset.busy = 'false';
    submitButton.disabled = document.body.dataset.briefingStatus !== 'DRAFT';
  }
});

uploadPhoto.addEventListener('click', () => void upload('PHOTO'));
uploadVideo.addEventListener('click', () => void upload('VIDEO'));
retryButton?.addEventListener('click', () => window.location.reload());

void load();
