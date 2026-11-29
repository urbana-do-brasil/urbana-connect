# MVP #69 — estado da implementação

**Atualizado em:** 29/11/2026. **Branch:** `feature/69-mvp-integration`.

## Integrado

- `#70`–`#72`: Pix, cartão à vista e cobrança conjunta discriminada; liberação por unidade.
- `#73`–`#75`: as quatro fichas oficiais estão habilitadas localmente, com respostas por pergunta, uploads vinculados, envio para revisão e correção por item. O catálogo confere JSONs e imagens dos quatro serviços.
- `#76`–`#78`: atendimento humano, agendamento e avisos transacionais; o envio pago continua desligado.
- `#79`–`#80`: retenção/expurgo e contingência de saldo.
- **Consentimento para menores:** API, página privada, termo versionado, CPF mascarado, gate e bloqueio de cobrança para unidades com pedido de consentimento. O checkout consulta o gate; o fluxo conversacional para abrir o pedido ainda falta.
- **Dados fiscais:** coleta única por pedido, validação de CPF/CNPJ, tomador reutilizado no Asaas e bloqueio da cobrança sem perfil.
- **Multiambiente conversacional:** pedido durável com lista numerada, ferramentas para consultar/adicionar/alterar/remover, novo resumo e aceite por item, roteamento entre cobrança unitária e conjunta, Pix ou cartão, uma cobrança ativa e pagamento tardio para revisão humana.

## Pendências para o aceite

- Pergunta conversacional que abre o consentimento de menores antes dos termos e registra a resposta durável no pedido.
- Aprovação/custo dos modelos de aviso na Meta; envio pago desligado.
- Ensaio conversacional multiambiente em homologação com Asaas sandbox, WhatsApp, agenda e acesso da arquiteta.
- Revisão jurídica dos termos e do consentimento.
- Cenário Playwright dedicado à ficha oficial completa.

## Evidência local

- Backend: **790 testes, 0 falhas, 0 erros, 0 ignorados** em 130 classes antes da integração multiambiente; testes direcionados do pedido multiambiente, catálogo, consentimento, fiscal e pagamento passaram depois.
- Frontend: **105 testes, 0 falhas**; `typecheck`, `lint` e build de produção passaram.
- Navegador: **19 cenários, 0 falhas** no Playwright com workers=1; 2 smoke live ignorados por exigirem stack externo.

Nenhuma cobrança real, nota fiscal, mensagem externa ou deploy foi executado.
