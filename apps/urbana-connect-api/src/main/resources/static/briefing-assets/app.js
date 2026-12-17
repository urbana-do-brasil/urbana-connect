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
const publication = document.getElementById('publication');
const publicationState = document.getElementById('publication-state');
const publicationYes = document.getElementById('publication-yes');
const publicationNo = document.getElementById('publication-no');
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
const officialForm = document.getElementById('official-form');
const formCover = document.getElementById('form-cover');
const formService = document.getElementById('form-service');
const formTitle = document.getElementById('form-title');
const formVersion = document.getElementById('form-version');
const formSections = document.getElementById('form-sections');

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

const CONTENT_CORRECTION_FIELDS = new Set(['ENVIRONMENT_NAME', 'MEASUREMENTS', 'NOTES']);
const FILE_TYPE_ACCEPT = {
  imagem: 'image/jpeg,image/png,image/webp',
  'vídeo': 'video/mp4,video/quicktime,video/webm',
  PDF: 'application/pdf',
};

let currentState = null;
let formDefinition = null;
let busy = false;
let saving = false;
let autosaveTimer = null;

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

function correctionQuestionIds() {
  const ids = currentState?.correctionQuestionIds;
  return Array.isArray(ids) ? ids : [];
}

function correctionAvailable() {
  return currentState?.status === 'CHANGES_REQUESTED'
    && (correctionFields().length > 0 || correctionQuestionIds().length > 0);
}

function allows(field) {
  if (currentState?.status === 'DRAFT') {
    return true;
  }
  return correctionAvailable() && correctionFields().includes(field);
}

function allowsQuestion(questionId) {
  if (currentState?.status === 'DRAFT') {
    return true;
  }
  return correctionAvailable()
    && correctionFields().includes('FORM_ANSWERS')
    && correctionQuestionIds().includes(questionId);
}

function canReplace(kind) {
  return correctionAvailable() && allows(kind === 'PHOTO' ? 'PHOTOS' : 'VIDEO');
}

function canReplaceAttachment(attachment) {
  if (attachment.questionId) {
    return allowsQuestion(attachment.questionId);
  }
  return canReplace(attachment.kind);
}

function questionById(questionId) {
  if (!formDefinition) return null;
  for (const section of formDefinition.sections) {
    const found = section.questions.find((question) => question.id === questionId);
    if (found) return found;
  }
  return null;
}

function missingLabel(code) {
  if (typeof code === 'string' && code.startsWith('QUESTION:')) {
    const question = questionById(code.slice('QUESTION:'.length));
    return question ? `Responda: ${question.label}` : 'Responda a pergunta indicada da ficha.';
  }
  return MISSING_LABELS[code] ?? code;
}

function renderAttachments(attachments) {
  attachmentList.replaceChildren();
  const counts = { PHOTO: 0, VIDEO: 0, DOCUMENT: 0 };
  attachments.forEach((attachment) => {
    counts[attachment.kind] = (counts[attachment.kind] ?? 0) + 1;
    const item = document.createElement('li');
    const label = document.createElement('span');
    const kindLabel = attachment.kind === 'PHOTO' ? 'Foto'
      : attachment.kind === 'VIDEO' ? 'Vídeo' : 'PDF';
    const question = attachment.questionId ? questionById(attachment.questionId) : null;
    label.textContent = `${kindLabel} ${counts[attachment.kind]}${question ? ` · ${question.label}` : ''}`;
    const actions = document.createElement('div');
    actions.className = 'attachment-actions';
    const link = document.createElement('a');
    link.href = attachment.url;
    link.target = '_blank';
    link.rel = 'noopener';
    link.textContent = 'Abrir';
    actions.append(link);
    if (canReplaceAttachment(attachment)) {
      const input = document.createElement('input');
      input.type = 'file';
      input.hidden = true;
      input.dataset.replaceFileId = attachment.id;
      input.accept = attachment.kind === 'PHOTO'
        ? 'image/jpeg,image/png,image/webp'
        : attachment.kind === 'VIDEO'
          ? 'video/mp4,video/quicktime,video/webm'
          : 'application/pdf';
      input.addEventListener('change', () => {
        const file = input.files?.[0];
        if (file) {
          void replaceAttachment(attachment.id, file, input);
        }
      });
      const replaceButton = document.createElement('button');
      replaceButton.type = 'button';
      replaceButton.className = 'button button-secondary button-small';
      replaceButton.dataset.replaceFileId = attachment.id;
      replaceButton.textContent = 'Substituir';
      replaceButton.setAttribute('aria-label', `Substituir ${kindLabel.toLowerCase()} ${counts[attachment.kind]}`);
      replaceButton.addEventListener('click', () => input.click());
      actions.append(input, replaceButton);
    }
    item.append(label, actions);
    attachmentList.append(item);
  });
  renderQuestionFiles(attachments);
}

function renderQuestionFiles(attachments) {
  if (!formDefinition) return;
  for (const section of formDefinition.sections) {
    for (const question of section.questions) {
      if (question.type !== 'FILE_UPLOAD') continue;
      const list = formSections.querySelector(`[data-upload-list="${question.id}"]`);
      if (!list) continue;
      list.replaceChildren();
      const files = attachments.filter((attachment) => attachment.questionId === question.id);
      if (files.length === 0) {
        const empty = document.createElement('li');
        empty.className = 'hint';
        empty.textContent = question.required ? 'Nenhum arquivo enviado ainda.' : 'Nenhum arquivo enviado.';
        list.append(empty);
        continue;
      }
      files.forEach((attachment) => {
        const item = document.createElement('li');
        const link = document.createElement('a');
        link.href = attachment.url;
        link.target = '_blank';
        link.rel = 'noopener';
        link.textContent = attachment.kind === 'PHOTO' ? 'Foto'
          : attachment.kind === 'VIDEO' ? 'Vídeo' : 'PDF';
        item.append(link);
        if (allowsQuestion(question.id)) {
          const input = document.createElement('input');
          input.type = 'file';
          input.hidden = true;
          input.accept = attachment.kind === 'PHOTO'
            ? 'image/jpeg,image/png,image/webp'
            : attachment.kind === 'VIDEO'
              ? 'video/mp4,video/quicktime,video/webm'
              : 'application/pdf';
          input.addEventListener('change', () => {
            const file = input.files?.[0];
            if (file) {
              void replaceAttachment(attachment.id, file, input);
            }
          });
          const button = document.createElement('button');
          button.type = 'button';
          button.className = 'button button-secondary button-small';
          button.textContent = 'Substituir';
          button.addEventListener('click', () => input.click());
          item.append(input, button);
        }
        list.append(item);
      });
    }
  }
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

  publicationYes.disabled = publicationNo.disabled = busy || saving;
  photoInput.disabled = !allows('PHOTOS');
  videoInput.disabled = !allows('VIDEO');
  uploadPhoto.disabled = !allows('PHOTOS') || busy;
  uploadVideo.disabled = !allows('VIDEO') || busy;
  for (const button of attachmentList.querySelectorAll('[data-replace-file-id]')) {
    button.disabled = busy;
  }
  if (formDefinition) {
    for (const question of formDefinition.sections.flatMap((section) => section.questions)) {
      const wrapper = formSections.querySelector(`[data-question-id="${question.id}"]`);
      if (!wrapper) continue;
      const allowed = allowsQuestion(question.id);
      for (const control of wrapper.querySelectorAll('input, textarea, select, button')) {
        control.disabled = !allowed || (busy && control.dataset.uploadButton === 'true');
      }
    }
  }
  saveButton.disabled = !(contentEditable || (status === 'DRAFT' && formDefinition)) || busy || saving;
  submitButton.disabled = !(status === 'DRAFT' || correctionAvailable()) || busy;
  saveButton.textContent = correction ? 'Salvar correção' : 'Salvar rascunho';
  submitButton.textContent = correction ? 'Reenviar para revisão' : 'Enviar para revisão';
  submitSection.hidden = !(status === 'DRAFT' || correctionAvailable());
  submitTitle.textContent = correction ? 'Reenviar para revisão' : 'Enviar para revisão';
  submitHint.textContent = correction
    ? 'Atualize somente os itens indicados pela arquiteta e reenvie. A unidade volta para a fila de revisão.'
    : 'Confira a ficha, as medidas e as fotos antes de enviar. Depois do envio, o briefing fica bloqueado para edição enquanto a arquiteta revisa.';
  mediaHint.textContent = correction
    ? 'Envie apenas os arquivos que a arquiteta pediu. Para trocar um arquivo errado, use Substituir no arquivo correspondente; os demais permanecem guardados.'
    : 'Envie pelo menos uma foto do ambiente. O vídeo é opcional neste primeiro envio.';
  videoLabel.textContent = allows('VIDEO') && correction ? 'Vídeo (solicitado pela arquiteta)' : 'Vídeo (opcional)';
}

function renderReview(state) {
  const status = state.status ?? 'DRAFT';
  const missing = Array.isArray(state.missingItems) ? state.missingItems : [];
  document.body.dataset.briefingStatus = status;
  reviewBanner.hidden = status === 'DRAFT';
  missingList.hidden = missing.length === 0;
  missingList.replaceChildren();
  missing.forEach((code) => {
    const item = document.createElement('li');
    item.textContent = missingLabel(code);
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

function renderPublication(choice) {
  publication.hidden = !choice?.photos?.length
    || choice.termsVersion !== document.getElementById('publication-version').textContent;
  if (publication.hidden) return;
  publicationNo.textContent = choice.authorized ? 'Retirar autorização' : 'Não, manter privadas';
  setStatus(publicationState, choice.authorized
    ? 'Divulgação autorizada para as fotos atuais.'
    : 'Fotos privadas. Divulgação não autorizada.');
}

async function decidePublication(authorized) {
  if (busy || saving || publication.hidden) return;
  const { termsVersion, photos, version } = currentState.photoPublication;
  busy = true;
  applyEditing();
  setStatus(publicationState, 'Registrando escolha…');
  try {
    const response = await fetch(`${apiBase}/photo-publication`, {
      method: 'PUT',
      credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ authorized, termsVersion, photos, version }),
    });
    if (!response.ok) throw new Error('Publication decision not confirmed');
    currentState.photoPublication = await response.json();
    renderPublication(currentState.photoPublication);
  } catch {
    setStatus(publicationState,
      'Não foi possível confirmar a escolha. Recarregue a ficha e confira ou peça ajuda pelo WhatsApp.', true);
  } finally {
    busy = false;
    applyEditing();
  }
}

publicationYes.addEventListener('click', () => void decidePublication(true));
publicationNo.addEventListener('click', () => void decidePublication(false));

function render(state) {
  currentState = state;
  const draft = state.draft ?? {};
  if (document.activeElement !== form.elements.environmentName) {
    form.elements.environmentName.value = draft.environmentName ?? '';
  }
  form.elements.widthMeters.value = draft.widthMeters ?? '';
  form.elements.lengthMeters.value = draft.lengthMeters ?? '';
  form.elements.ceilingMeters.value = draft.ceilingMeters ?? '';
  if (document.activeElement !== form.elements.notes) {
    form.elements.notes.value = draft.notes ?? '';
  }
  if (formDefinition) {
    renderOfficialForm();
    applyFormValues(state.answers ?? {});
    applyVisibility();
  }
  renderAttachments(state.attachments ?? []);
  renderReview(state);
  renderPublication(state.photoPublication);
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

function renderOfficialForm() {
  officialForm.hidden = false;
  formService.textContent = formDefinition.title;
  formTitle.textContent = `Ficha oficial · ${currentState?.serviceName ?? formDefinition.title}`;
  formVersion.textContent = `Versão ${formDefinition.version}`;
  if (formDefinition.theme.coverPath) {
    formCover.onerror = () => {
      formCover.hidden = true;
    };
    formCover.src = formDefinition.theme.coverPath;
    formCover.alt = `Capa ${formDefinition.title}`;
    formCover.hidden = false;
  }
  if (formSections.dataset.renderedVersion === formDefinition.version) {
    return;
  }
  formSections.replaceChildren();
  for (const section of formDefinition.sections) {
    const card = document.createElement('section');
    card.className = 'card form-section';
    card.dataset.sectionNumber = String(section.number);
    const heading = document.createElement('h2');
    heading.textContent = section.title;
    card.append(heading);
    if (section.description) {
      const description = document.createElement('p');
      description.className = 'form-section__description';
      description.textContent = section.description;
      card.append(description);
    }
    for (const question of section.questions) {
      card.append(buildQuestion(question));
    }
    formSections.append(card);
  }
  formSections.dataset.renderedVersion = formDefinition.version;
  formSections.addEventListener('input', scheduleSave);
  formSections.addEventListener('change', (event) => {
    if (event.target instanceof HTMLInputElement && event.target.type === 'radio') {
      applyVisibility();
    }
    scheduleSave();
  });
}

function buildQuestion(question) {
  const wrapper = document.createElement('fieldset');
  wrapper.className = 'form-question';
  wrapper.dataset.questionId = question.id;
  const legend = document.createElement('legend');
  legend.className = 'form-question__legend';
  legend.textContent = question.label;
  if (question.required) {
    const required = document.createElement('span');
    required.className = 'form-required';
    required.textContent = ' *';
    required.setAttribute('aria-label', 'obrigatória');
    legend.append(required);
  }
  wrapper.append(legend);
  if (question.description) {
    const description = document.createElement('p');
    description.className = 'form-question__description';
    description.textContent = question.description;
    wrapper.append(description);
  }
  switch (question.type) {
    case 'SHORT_TEXT':
      wrapper.append(buildTextInput(question, 'input'));
      break;
    case 'PARAGRAPH':
      wrapper.append(buildTextInput(question, 'textarea'));
      break;
    case 'SINGLE_CHOICE':
    case 'RATING':
      wrapper.append(buildOptions(question, false));
      break;
    case 'MULTIPLE_CHOICE':
      wrapper.append(buildOptions(question, true));
      break;
    case 'FILE_UPLOAD':
      wrapper.append(buildUpload(question));
      break;
    case 'VIDEO_GUIDANCE':
      wrapper.append(buildGuidance(question));
      break;
    default:
      break;
  }
  return wrapper;
}

function buildTextInput(question, tag) {
  const control = document.createElement(tag);
  control.name = question.id;
  control.id = `answer-${question.id}`;
  control.className = 'form-text';
  if (tag === 'textarea') {
    control.rows = 4;
    control.maxLength = 4000;
  } else {
    control.type = 'text';
    control.maxLength = 4000;
    control.autocomplete = 'off';
  }
  const label = document.createElement('label');
  label.className = 'sr-only';
  label.htmlFor = control.id;
  label.textContent = question.label;
  const container = document.createElement('div');
  container.append(label, control);
  return container;
}

function buildOptions(question, multiple) {
  const container = document.createElement('div');
  container.className = question.type === 'RATING' ? 'form-options form-options--rating' : 'form-options';
  for (const option of question.options) {
    const label = document.createElement('label');
    label.className = 'form-option';
    const input = document.createElement('input');
    input.type = multiple ? 'checkbox' : 'radio';
    input.name = question.id;
    input.value = option.label;
    label.append(input);
    const text = document.createElement('span');
    text.className = 'form-option__label';
    text.textContent = question.type === 'RATING' ? `${option.label} ★` : option.label;
    label.append(text);
    if (option.imagePath) {
      const image = document.createElement('img');
      image.className = 'form-option__image';
      image.src = option.imagePath;
      image.alt = '';
      image.loading = 'lazy';
      if (option.imageWidth && option.imageHeight) {
        image.width = option.imageWidth;
        image.height = option.imageHeight;
      }
      label.append(image);
    }
    container.append(label);
  }
  return container;
}

function buildUpload(question) {
  const container = document.createElement('div');
  container.className = 'form-upload';
  const input = document.createElement('input');
  input.type = 'file';
  input.multiple = true;
  input.id = `upload-${question.id}`;
  input.dataset.uploadQuestion = question.id;
  input.accept = (question.fileSpec?.types ?? [])
    .map((type) => FILE_TYPE_ACCEPT[type] ?? '')
    .filter(Boolean)
    .join(',');
  const label = document.createElement('label');
  label.className = 'field';
  const caption = document.createElement('span');
  caption.textContent = question.fileSpec
    ? `Arquivos (até ${question.fileSpec.maxFiles}, ${question.fileSpec.maxMegabytes} MB cada)`
    : 'Arquivos';
  label.append(caption, input);
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'button';
  button.dataset.uploadButton = 'true';
  button.textContent = 'Enviar arquivos';
  button.addEventListener('click', () => void uploadQuestionFiles(question, input, button));
  const list = document.createElement('ul');
  list.className = 'attachments';
  list.dataset.uploadList = question.id;
  container.append(label, button, list);
  return container;
}

function buildGuidance(question) {
  const paragraph = document.createElement('p');
  paragraph.className = 'form-guidance';
  if (question.videoUrl) {
    const link = document.createElement('a');
    link.href = question.videoUrl;
    link.target = '_blank';
    link.rel = 'noopener';
    link.textContent = 'Veja o vídeo de orientação no YouTube ▶️';
    paragraph.append(link);
  } else {
    paragraph.textContent = question.label;
  }
  return paragraph;
}

function currentAnswerValue(question) {
  const wrapper = formSections.querySelector(`[data-question-id="${question.id}"]`);
  if (!wrapper) {
    return currentState?.answers?.[question.id] ?? [];
  }
  if (question.type === 'SINGLE_CHOICE' || question.type === 'RATING') {
    const selected = wrapper.querySelector('input[type="radio"]:checked');
    return selected ? [selected.value] : [];
  }
  if (question.type === 'MULTIPLE_CHOICE') {
    return [...wrapper.querySelectorAll('input[type="checkbox"]:checked')]
      .map((input) => input.value);
  }
  const control = wrapper.querySelector('input, textarea');
  return control?.value?.trim() ? [control.value.trim()] : [];
}

function visibleSections() {
  if (!formDefinition) return [];
  const byNumber = new Map(formDefinition.sections.map((section) => [section.number, section]));
  const visited = new Set();
  const visible = [];
  let current = formDefinition.sections[0]?.number ?? null;
  while (current !== null && byNumber.has(current) && !visited.has(current)) {
    visited.add(current);
    const section = byNumber.get(current);
    visible.push(section);
    let next = null;
    for (const question of section.questions) {
      if (question.type !== 'SINGLE_CHOICE') continue;
      const value = currentAnswerValue(question)[0];
      const option = question.options.find((candidate) => candidate.label === value
        && candidate.nextSection !== null);
      if (option) {
        next = option.nextSection;
        break;
      }
    }
    current = next ?? section.nextSection;
  }
  return visible;
}

function applyVisibility() {
  if (!formDefinition) return;
  const visible = new Set(visibleSections().map((section) => section.number));
  for (const card of formSections.querySelectorAll('[data-section-number]')) {
    card.hidden = !visible.has(Number(card.dataset.sectionNumber));
  }
}

function applyFormValues(answers) {
  if (!formDefinition) return;
  for (const question of formDefinition.sections.flatMap((section) => section.questions)) {
    const wrapper = formSections.querySelector(`[data-question-id="${question.id}"]`);
    if (!wrapper) continue;
    const values = answers[question.id] ?? [];
    if (question.type === 'SHORT_TEXT' || question.type === 'PARAGRAPH') {
      const control = wrapper.querySelector('input, textarea');
      if (control && document.activeElement !== control) {
        control.value = values[0] ?? '';
      }
      continue;
    }
    if (question.type === 'SINGLE_CHOICE' || question.type === 'RATING'
      || question.type === 'MULTIPLE_CHOICE') {
      for (const input of wrapper.querySelectorAll('input[type="radio"], input[type="checkbox"]')) {
        input.checked = values.includes(input.value);
      }
    }
  }
}

function collectAnswers() {
  const answers = {};
  if (!formDefinition) return answers;
  for (const section of visibleSections()) {
    for (const question of section.questions) {
      const wrapper = formSections.querySelector(`[data-question-id="${question.id}"]`);
      if (!wrapper) continue;
      if (question.type === 'SHORT_TEXT' || question.type === 'PARAGRAPH') {
        const control = wrapper.querySelector('input, textarea');
        const value = control?.value?.trim();
        if (value) answers[question.id] = [value];
        continue;
      }
      if (question.type === 'SINGLE_CHOICE' || question.type === 'RATING') {
        const selected = wrapper.querySelector('input[type="radio"]:checked');
        if (selected) answers[question.id] = [selected.value];
        continue;
      }
      if (question.type === 'MULTIPLE_CHOICE') {
        const selected = [...wrapper.querySelectorAll('input[type="checkbox"]:checked')]
          .map((input) => input.value);
        if (selected.length > 0) answers[question.id] = selected;
      }
    }
  }
  return answers;
}

function scheduleSave() {
  clearTimeout(autosaveTimer);
  autosaveTimer = setTimeout(() => {
    if (busy) scheduleSave();
    else void saveDraft(true);
  }, 700);
}

async function load() {
  try {
    const sessionResponse = await fetch(`${apiBase}/session`, {
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (sessionResponse.status === 401) {
      window.location.reload();
      return;
    }
    if (sessionResponse.status === 423) {
      showError('O briefing está bloqueado até a confirmação integral do pagamento.');
      return;
    }
    if (!sessionResponse.ok) {
      showError('Não foi possível carregar o briefing agora.');
      return;
    }
    const formResponse = await fetch(`${apiBase}/form`, {
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (formResponse.status === 401) {
      window.location.reload();
      return;
    }
    if (formResponse.ok) {
      const candidate = await formResponse.json();
      formDefinition = candidate && Array.isArray(candidate.sections) ? candidate : null;
    } else if (formResponse.status === 409) {
      formDefinition = null;
    } else {
      showError('Não foi possível carregar a ficha oficial do serviço.');
      return;
    }
    render(await sessionResponse.json());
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

async function saveDraft(silent) {
  if (saving || busy) return;
  clearTimeout(autosaveTimer);
  saving = true;
  applyEditing();
  if (!silent) setStatus(saveStatus, 'Salvando…');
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
        answers: collectAnswers(),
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
    if (!silent) {
      setStatus(saveStatus, currentState?.status === 'CHANGES_REQUESTED'
        ? 'Correção salva.' : 'Rascunho salvo.');
    }
  } catch {
    setStatus(saveStatus, 'Não foi possível salvar agora. Tente novamente.', true);
  } finally {
    saving = false;
    applyEditing();
  }
}

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  await saveDraft(false);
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

function kindForFile(file) {
  if (file.type.startsWith('image/')) return 'PHOTO';
  if (file.type.startsWith('video/')) return 'VIDEO';
  if (file.type === 'application/pdf' || file.name.toLowerCase().endsWith('.pdf')) return 'DOCUMENT';
  return null;
}

async function uploadQuestionFiles(question, input) {
  const files = Array.from(input.files ?? []);
  if (files.length === 0) {
    setStatus(uploadStatus, 'Escolha ao menos um arquivo.', true);
    return;
  }
  busy = true;
  applyEditing();
  setStatus(uploadStatus, 'Enviando arquivos da ficha…');
  try {
    for (const file of files) {
      const kind = kindForFile(file);
      if (!kind) {
        setStatus(uploadStatus, 'Envie imagem, vídeo ou PDF.', true);
        return;
      }
      const body = new FormData();
      body.append('file', file);
      const params = new URLSearchParams({ kind, questionId: question.id });
      const response = await fetch(`${apiBase}/files?${params.toString()}`, {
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
          ? 'A arquiteta não liberou esta pergunta para correção.'
          : 'Este briefing não está mais disponível para edição.', true);
        return;
      }
      if (response.status === 413) {
        setStatus(uploadStatus, 'O arquivo é maior do que o limite permitido.', true);
        return;
      }
      if (response.status === 415) {
        setStatus(uploadStatus, 'O tipo do arquivo não é aceito nesta pergunta.', true);
        return;
      }
      if (!response.ok) {
        setStatus(uploadStatus, 'Não foi possível enviar o arquivo. Tente novamente.', true);
        return;
      }
    }
    input.value = '';
    await refresh();
    setStatus(uploadStatus, 'Arquivo da ficha enviado.');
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
      setStatus(submitStatus, missing.map((code) => missingLabel(code)).join(' '), true);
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
