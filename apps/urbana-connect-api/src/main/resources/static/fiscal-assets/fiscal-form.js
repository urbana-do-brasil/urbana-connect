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
let pixCheckout = false;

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
    if (pixCheckout) {
      document.title = 'Checkout — Urbana';
      document.querySelector('h1').textContent = 'Checkout';
    }
    if (pixCheckout && state.status === 'USED') {
      showRecorded();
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
    const result = await response.json().catch(() => ({}));
    if (!response.ok) {
      status.textContent = 'Confira os dados e tente novamente.';
      status.dataset.error = 'true';
      return;
    }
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
  document.getElementById('legacy-next-step').hidden = pixCheckout;
  document.getElementById('card-next-step').hidden = !pixCheckout;
  pixForm.hidden = !pixCheckout;
  pixForm.elements.namedItem('verificationCode').value = code;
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
      pixStatus.textContent = 'Não foi possível gerar o Pix. Confira o código e o estado do pedido.';
      return;
    }
    const result = await response.json();
    const amount = new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' });
    document.getElementById('pix-amount').textContent = `Pix de ${amount.format(result.amount)}`;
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
