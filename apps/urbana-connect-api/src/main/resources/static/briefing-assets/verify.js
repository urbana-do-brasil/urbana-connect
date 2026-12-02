const token = decodeURIComponent(window.location.pathname.split('/').filter(Boolean).pop() ?? '');
const apiBase = `/briefing/${encodeURIComponent(token)}/api`;

const loading = document.getElementById('loading');
const verification = document.getElementById('verification');
const errorBox = document.getElementById('error');
const errorMessage = document.getElementById('error-message');
const codeElement = document.getElementById('verification-code');
const maskedPhone = document.getElementById('masked-phone');
const status = document.getElementById('verification-status');
const copyButton = document.getElementById('copy-code');
const checkButton = document.getElementById('check-verification');
const retryButton = document.getElementById('retry');

let currentCode = '';
let pollHandle = null;

function showError(message) {
  loading.hidden = true;
  verification.hidden = true;
  errorBox.hidden = false;
  errorMessage.textContent = message;
  if (pollHandle !== null) {
    window.clearInterval(pollHandle);
    pollHandle = null;
  }
}

function setStatus(message, isError = false) {
  status.textContent = message;
  status.dataset.error = isError ? 'true' : 'false';
}

async function requestCode() {
  try {
    const response = await fetch(`${apiBase}/verification`, {
      method: 'POST',
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (response.status === 423) {
      showError('O briefing ainda está bloqueado até a confirmação integral do pagamento.');
      return;
    }
    if (!response.ok) {
      showError('Não foi possível gerar o código de confirmação agora. Tente novamente em instantes.');
      return;
    }
    const body = await response.json();
    currentCode = body.code;
    codeElement.textContent = body.code;
    maskedPhone.textContent = body.maskedPhone;
    if (body.simulator) {
      document.getElementById('verification-heading').textContent = 'Confirme pela conversa local';
      document.getElementById('verification-instructions').textContent =
        'Neste teste, envie o código no simulador, na conversa da contratação. O link sozinho não libera o briefing.';
      document.getElementById('verification-destination').textContent =
        'Envie esta mensagem na conversa local da contratação';
    }
    loading.hidden = true;
    verification.hidden = false;
    startPolling();
  } catch {
    showError('Não foi possível conectar. Verifique sua internet e tente novamente.');
  }
}

function startPolling() {
  if (pollHandle !== null) {
    return;
  }
  pollHandle = window.setInterval(checkSession, 3000);
}

async function checkSession(manual = false) {
  try {
    const response = await fetch(`${apiBase}/session`, {
      credentials: 'same-origin',
      cache: 'no-store',
    });
    if (response.ok) {
      if (pollHandle !== null) {
        window.clearInterval(pollHandle);
        pollHandle = null;
      }
      window.location.reload();
      return true;
    }
    if (manual) {
      setStatus('Ainda não confirmamos este código. Envie a mensagem exatamente como mostrada.', true);
    }
    return false;
  } catch {
    if (manual) {
      setStatus('Não foi possível verificar agora. Tente novamente.', true);
    }
    return false;
  }
}

copyButton?.addEventListener('click', async () => {
  if (!currentCode) {
    return;
  }
  try {
    await navigator.clipboard.writeText(currentCode);
    setStatus('Código copiado. Envie-o na conversa indicada acima.');
  } catch {
    setStatus('Selecione o código acima e envie-o na conversa indicada.');
  }
});

checkButton?.addEventListener('click', () => {
  setStatus('Verificando…');
  void checkSession(true);
});

retryButton?.addEventListener('click', () => window.location.reload());

void requestCode();
