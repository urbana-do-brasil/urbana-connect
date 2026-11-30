(() => {
  const form = document.getElementById('consent-form');
  if (!form) {
    return;
  }
  const status = document.getElementById('form-status');
  const button = form.querySelector('button[type="submit"]');

  const value = (name) => {
    const control = form.elements.namedItem(name);
    return control ? String(control.value || '').trim() : '';
  };

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!form.reportValidity()) {
      return;
    }
    const declaration = form.elements.namedItem('declarationAccepted');
    const body = {
      verificationCode: value('verificationCode'),
      guardianName: value('guardianName'),
      guardianCpf: value('guardianCpf'),
      guardianAddress: value('guardianAddress'),
      guardianContact: value('guardianContact'),
      guardianEmail: value('guardianEmail'),
      childName: value('childName'),
      childBirthDate: value('childBirthDate'),
      declarationAccepted: Boolean(declaration && declaration.checked),
      termsVersion: value('termsVersion'),
      termsHash: value('termsHash')
    };

    button.disabled = true;
    status.textContent = 'Registrando consentimento...';
    try {
      const response = await fetch(form.action, {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify(body),
        credentials: 'same-origin'
      });
      const payload = await response.json().catch(() => ({}));
      if (!response.ok) {
        status.textContent = payload.message
            || 'Não foi possível registrar o consentimento. Confira os dados e tente novamente.';
        button.disabled = false;
        return;
      }
      status.textContent = 'Consentimento registrado.';
      window.location.reload();
    } catch (failure) {
      status.textContent = 'Não foi possível registrar o consentimento agora. Tente novamente.';
      button.disabled = false;
    }
  });
})();
