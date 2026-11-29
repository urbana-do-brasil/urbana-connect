# MVP #69 — estado da implementação

**Atualizado em:** 29/11/2026. **Branch:** `feature/69-mvp-integration`.

## Integrado

- `#70`–`#72`: Pix, cartão à vista e cobrança conjunta discriminada; a cobrança conjunta aceita cartão e mantém a liberação por unidade.
- `#73`–`#75`: as quatro fichas oficiais estão habilitadas localmente, com respostas por pergunta, uploads vinculados, envio para revisão e correção por item. Interiores tem o caminho de integração coberto; os quatro JSONs e assets são carregados por teste.
- `#76`–`#78`: atendimento humano, agendamento e avisos transacionais seguem implementados; o envio pago continua desligado.
- `#79`–`#80`: retenção/expurgo e contingência de saldo seguem cobertos.
- **Consentimento para menores:** API, página privada, termo versionado, CPF mascarado, gate e bloqueio de cobrança para unidades com pedido de consentimento. O fluxo conversacional ainda não cria esse pedido automaticamente.
- **Dados fiscais:** coleta única por pedido, validação de CPF/CNPJ, tomador reutilizado no Asaas e bloqueio da cobrança sem perfil.
- Documentação, JSONs e imagens dos formulários versionados.

## Pendências para o aceite

- Fluxo conversacional multiambiente pelo chat (lista, adicionar/alterar/remover, novo resumo/aceite e roteamento para a cobrança conjunta).
- Pergunta conversacional que abre o consentimento de menores antes dos termos.
- Aprovação/custo dos modelos de aviso na Meta; envio pago desligado.
- Ensaio em homologação com Asaas sandbox, WhatsApp, agenda e acesso da arquiteta.
- Revisão jurídica dos termos e do consentimento.

## Evidência local

- Backend: `./gradlew clean test -x jacocoTestReport` → **790 testes, 0 falhas, 0 erros, 0 ignorados** em 130 classes, com MongoDB isolado em Testcontainers.
- Formulários oficiais: teste de catálogo carrega as quatro fichas e confere a presença de cada imagem copiada.
- Frontend: **105 testes, 0 falhas**; `typecheck`, `lint` e build de produção passaram.
- Navegador: **19 cenários, 0 falhas** no Playwright com workers=1; 2 cenários live foram ignorados por exigirem o stack externo. O fluxo oficial completo ainda precisa de cenário próprio.
- Fiscal, consentimento, cobrança conjunta e checkout: suítes direcionadas passaram após a integração.

Nenhuma cobrança real, nota fiscal, mensagem externa ou deploy foi executado.
