# MVP #69 — estado da implementação

**Atualizado em:** 29/11/2026. **Branch:** `feature/69-mvp-integration`.

## Integrado

- `#70`–`#72`: Pix, cartão à vista e cobrança conjunta discriminada; liberação por unidade.
- `#73`–`#75`: as quatro fichas oficiais estão habilitadas localmente, com respostas por pergunta, uploads vinculados, envio para revisão e correção por item. O catálogo confere JSONs e imagens dos quatro serviços.
- `#76`–`#78`: atendimento humano, agendamento e avisos transacionais; o envio pago continua desligado.
- `#79`–`#80`: retenção/expurgo e contingência de saldo.
- **Consentimento para menores:** API, página privada, termo versionado, CPF mascarado, gate e bloqueio de cobrança. O fluxo conversacional abre o pedido com `open_minor_consent` antes dos termos, e o checkout consulta o gate.
- **Dados fiscais:** coleta única por pedido, validação de CPF/CNPJ, tomador reutilizado no Asaas e bloqueio da cobrança sem perfil.
- **Multiambiente conversacional:** pedido durável com lista numerada, ferramentas para consultar/adicionar/alterar/remover, novo resumo e aceite por item, roteamento entre cobrança unitária e conjunta, Pix ou cartão, uma cobrança ativa e pagamento tardio para revisão humana.

## Decisões aplicadas

- Os dados fiscais, inclusive a classificação PF/PJ, são coletados na página privada de pagamento. O briefing não repete esse bloco; a seção não fiscal “Vamos nos conhecer melhor” permanece para os dois tipos de pessoa.
- O upload obrigatório das fichas pede fotos e desenho, com as instruções específicas de Reforma e móveis reaproveitados. O backend mantém limites de segurança menores que os 10 arquivos/100 MB do Google Forms.
- Os links fiscais e de consentimento são opacos, de uso único e expiram. Cada link exige um código de seis dígitos entregue em mensagem separada na conversa; o link sozinho não conclui o dado fiscal nem o aceite.

## Pendências para o aceite

- Aprovação/custo dos modelos de aviso na Meta; envio pago desligado. Se o código for enviado fora da janela, ele também depende de modelo aprovado.
- Ensaio em homologação com Asaas sandbox, WhatsApp, agenda e acesso da arquiteta.
- Revisão jurídica dos termos e do consentimento.
- A arquiteta confirmar os limites de arquivo que a operação aceita.

## Evidência local

- Backend: **808 testes, 0 falhas, 0 erros, 0 ignorados** em 134 classes, incluindo multiambiente, consentimento, fiscal, formulários e pagamento.
- Plugin Hermes: **20 testes, 0 falhas**.
- Frontend: **105 testes, 0 falhas**; `typecheck`, `lint` e build de produção passaram.
- Navegador: **20 cenários, 0 falhas** no Playwright com workers=1; 2 smoke live ignorados por exigirem stack externo.

Nenhuma cobrança real, nota fiscal, mensagem externa ou deploy foi executado.
