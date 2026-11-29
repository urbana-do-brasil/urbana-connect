const token = decodeURIComponent(window.location.pathname.split('/').filter(Boolean).pop() ?? '');
const api = `/pagamento/dados-fiscais/${encodeURIComponent(token)}/api`;
const form = document.getElementById('fiscal-form');
const loading = document.getElementById('loading');
const errorBox = document.getElementById('error');
const errorMessage = document.getElementById('error-message');
const success = document.getElementById('success');
const successDetail = document.getElementById('success-detail');
const status = document.getElementById('status');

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
    form.hidden = true;
    success.hidden = false;
    successDetail.textContent = result.taxIdMasked ? `Documento: ${result.taxIdMasked}` : '';
  } catch {
    status.textContent = 'Não foi possível salvar agora. Tente novamente.';
    status.dataset.error = 'true';
  } finally {
    button.disabled = false;
  }
});

void load();
