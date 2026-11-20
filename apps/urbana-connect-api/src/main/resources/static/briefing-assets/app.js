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
const retryButton = document.getElementById('retry');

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

function render(state) {
  const draft = state.draft ?? {};
  form.elements.environmentName.value = draft.environmentName ?? '';
  form.elements.widthMeters.value = draft.widthMeters ?? '';
  form.elements.lengthMeters.value = draft.lengthMeters ?? '';
  form.elements.ceilingMeters.value = draft.ceilingMeters ?? '';
  form.elements.notes.value = draft.notes ?? '';
  renderAttachments(state.attachments ?? []);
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
    if (!response.ok) {
      setStatus(saveStatus, 'Não foi possível salvar. Confira as medidas e tente novamente.', true);
      return;
    }
    render(await response.json());
    setStatus(saveStatus, 'Rascunho salvo.');
  } catch {
    setStatus(saveStatus, 'Não foi possível salvar agora. Tente novamente.', true);
  } finally {
    saveButton.disabled = false;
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
    button.disabled = false;
  }
}

uploadPhoto.addEventListener('click', () => void upload('PHOTO'));
uploadVideo.addEventListener('click', () => void upload('VIDEO'));
retryButton?.addEventListener('click', () => window.location.reload());

void load();
