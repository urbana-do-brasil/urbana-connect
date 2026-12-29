const token = decodeURIComponent(window.location.pathname.split('/').filter(Boolean).pop() ?? '');
const api = `/pagamento/dados-fiscais/${encodeURIComponent(token)}/api`;
const form = document.getElementById('fiscal-form');
const loading = document.getElementById('loading');
const errorBox = document.getElementById('error');
const errorMessage = document.getElementById('error-message');
const success = document.getElementById('success');
const successDetail = document.getElementById('success-detail');
const status = document.getElementById('status');
const pixForm = document.getElementById('pix-form');
const access = document.getElementById('order-access');
const summary = document.getElementById('order-summary');
const currency = new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' });
let pixCheckout = false;
let alreadyRecorded = false;
let paymentMethod;
let total;

const unavailable = 'Este link venceu ou o pedido mudou. Peça um novo link na conversa para continuar.';
const invalidCode = 'Confira se o código recebido na conversa corresponde a este link.';
const contact = 'Peça ajuda à equipe da Urbana na conversa, sem enviar documentos.';
const resume = 'Após a revisão, retome este pedido pelo link com os mesmos dados. Se o link vencer, peça outro.';
const errors = new Map([
  ['FISCAL_REVIEW_REQUIRED', 'Recebemos seus dados. O financeiro da Urbana vai revisar o cadastro. Acompanhe pelo WhatsApp, sem enviar documentos. ' + resume],
  ['FISCAL_PROFILE_LOCKED', 'O pedido já tem dados fiscais diferentes. ' + contact],
  ['INVALID_FISCAL_DATA', 'Confira o documento, o nome, o e-mail, o telefone e o endereço antes de salvar.'],
  ['PROVIDER_UNAVAILABLE', 'O serviço está indisponível. Tente de novo em alguns minutos com os mesmos dados.'],
  ['PROVIDER_AUTHORIZATION_FAILED', 'Não conseguimos acessar o serviço de pagamento. ' + contact],
  ['INVALID_CODE', invalidCode],
  ['FISCAL_FORM_UNAVAILABLE', unavailable],
]);

async function explain(response) {
  const result = await response.json().catch(() => null);
  if (errors.has(result?.error)) return errors.get(result.error);
  if (response.status === 410) return unavailable;
  if ([401, 403].includes(response.status)) return 'Acesso negado. ' + contact;
  return 'Não conseguimos concluir agora. Tente novamente mais tarde.';
}

function renderSummary(order) {
  paymentMethod = order.paymentMethod;
  total = order.total;
  const list = document.getElementById('order-items');
  list.replaceChildren();
  for (const item of order.items) {
    const row = document.createElement('li');
    const description = document.createElement('span');
    description.textContent = [item.service, item.environment].filter(Boolean).join(' · ');
    const value = document.createElement('strong');
    value.textContent = currency.format(item.amount);
    row.append(description, value);
    list.append(row);
  }
  document.getElementById('order-total').textContent = 'Total de ' + currency.format(total);
  const methods = { PIX: 'Pix', CREDIT_CARD: 'Cartão de crédito à vista' };
  document.getElementById('order-method').textContent = methods[paymentMethod] ?? 'Meio de pagamento a confirmar na conversa.';
  summary.hidden = false;
  document.getElementById('summary-heading').focus();
}

access.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = access.querySelector('button');
  const feedback = document.getElementById('access-status');
  const code = access.elements.namedItem('verificationCode').value;
  button.disabled = true;
  feedback.textContent = 'Conferindo pedido…';
  try {
    const response = await fetch(api + '/summary', {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ verificationCode: code }),
      cache: 'no-store',
    });
    if (!response.ok) {
      feedback.textContent = await explain(response);
      return;
    }
    renderSummary(await response.json());
    access.hidden = true;
    access.reset();
    if (alreadyRecorded) {
      showRecorded(code);
    } else {
      const field = form.elements.namedItem('verificationCode');
      field.value = code;
      field.closest('label').hidden = true;
      form.hidden = false;
    }
  } catch {
    feedback.textContent = 'Não foi possível consultar seu pedido. Confira sua conexão e tente de novo.';
  } finally {
    button.disabled = false;
  }
});

function showError(message) {
  loading.hidden = true;
  form.hidden = true;
  success.hidden = true;
  errorBox.hidden = false;
  errorMessage.textContent = message;
}

async function load() {
  try {
    const response = await fetch(api, { cache: 'no-store' });
    if (!response.ok) {
      showError('Este link expirou ou já foi utilizado. Peça um novo link pelo atendimento.');
      return;
    }
    const state = await response.json();
    pixCheckout = state.pixCheckout === true;
    if (pixCheckout && ['PENDING', 'USED'].includes(state.status)) {
      document.title = 'Seu pedido | Urbana';
      document.querySelector('h1').textContent = 'Seu pedido';
      alreadyRecorded = state.status === 'USED';
      loading.hidden = true;
      access.hidden = false;
      return;
    }
    if (state.status !== 'PENDING') {
      showError('Este link expirou ou já foi utilizado. Peça um novo link pelo atendimento.');
      return;
    }
    loading.hidden = true;
    form.hidden = false;
  } catch {
    showError('Não foi possível carregar o formulário. Verifique sua conexão.');
  }
}

form.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = form.querySelector('button[type="submit"]');
  button.disabled = true;
  status.textContent = 'Salvando…';
  status.dataset.error = 'false';
  const body = Object.fromEntries(new FormData(form));
  try {
    const response = await fetch(api, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(body),
      cache: 'no-store',
    });
    if (!response.ok) {
      status.textContent = await explain(response);
      status.dataset.error = 'true';
      return;
    }
    const result = await response.json();
    form.reset();
    showRecorded(body.verificationCode);
    successDetail.textContent = result.taxIdMasked ? `Documento: ${result.taxIdMasked}` : '';
  } catch {
    status.textContent = 'Não foi possível salvar agora. Tente novamente.';
    status.dataset.error = 'true';
  } finally {
    button.disabled = false;
  }
});

function showRecorded(code = '') {
  loading.hidden = true;
  form.hidden = true;
  success.hidden = false;
  const pixSelected = pixCheckout && paymentMethod === 'PIX';
  const cardSelected = pixCheckout && paymentMethod === 'CREDIT_CARD';
  const legacySelected = !pixCheckout || !paymentMethod;
  document.getElementById('legacy-next-step').hidden = !legacySelected;
  document.getElementById('card-next-step').hidden = !cardSelected;
  pixForm.hidden = !pixSelected;
  const field = pixForm.elements.namedItem('verificationCode');
  field.value = code;
  field.closest('label').hidden = Boolean(code);
}

pixForm.addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = pixForm.querySelector('button');
  const pixStatus = document.getElementById('pix-status');
  button.disabled = true;
  pixStatus.textContent = 'Gerando Pix…';
  try {
    const response = await fetch(`${api}/pix`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(Object.fromEntries(new FormData(pixForm))),
      cache: 'no-store',
    });
    if (!response.ok) {
      pixStatus.textContent = await explain(response);
      return;
    }
    const result = await response.json();
    if (result.amount !== total) {
      document.getElementById('pix-details').hidden = true;
      pixStatus.textContent = 'O valor do Pix está diferente do pedido. Não pague. ' + contact;
      return;
    }
    document.getElementById('pix-amount').textContent = `Pix de ${currency.format(result.amount)}`;
    if (result.qrCodeBase64) {
      const qr = document.getElementById('pix-qr');
      qr.src = `data:image/png;base64,${result.qrCodeBase64}`;
      qr.hidden = false;
    }
    if (result.copyPaste) {
      document.getElementById('pix-payload').value = result.copyPaste;
      document.getElementById('pix-payload-label').hidden = false;
    }
    if (result.invoiceUrl?.startsWith('https://')) {
      const invoice = document.getElementById('pix-invoice');
      invoice.href = result.invoiceUrl;
      invoice.hidden = false;
    }
    document.getElementById('pix-details').hidden = false;
    if (!result.qrCodeBase64 || !result.copyPaste) {
      pixStatus.textContent = 'O QR Code e o Pix Copia e Cola ainda não estão disponíveis. Tente gerar novamente.';
      return;
    }
    pixForm.reset();
    pixForm.hidden = true;
  } catch {
    pixStatus.textContent = 'Não foi possível gerar o Pix agora. Tente novamente.';
  } finally {
    button.disabled = false;
  }
});

void load();
