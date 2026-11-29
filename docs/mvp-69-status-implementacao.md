# MVP #69 — estado da implementação

**Atualizado em:** 29/11/2026. **Branch:** `feature/69-mvp-integration`.

## Integrado

- `#71`/`#72`: cobrança conjunta com **cartão à vista** além de Pix, itens discriminados no Checkout do Asaas e liberação por unidade.
- **Formulários oficiais:** página dinâmica, respostas por pergunta, uploads vinculados à pergunta, revisão por item e painel da arquiteta. As quatro fichas extraídas estão disponíveis; Interiores é o caminho coberto por testes de integração.
- **Consentimento para menores:** backend, página privada, termo versionado/hasheado, CPF mascarado e gate reutilizável. O checkout ainda não chama o gate.
- **Dados fiscais:** coleta em bloco após o aceite e antes da cobrança, validação de CPF/CNPJ, persistência separada e reutilização do tomador no Asaas. Nenhuma emissão automática de nota.
- Documentação, JSONs e imagens dos formulários foram versionados.

## Ainda não integrado

- O checkout ainda não chama o gate de consentimento de menores nem guarda a resposta durável de “espaço para menor”.
- O fluxo conversacional multiambiente pelo chat continua pendente; a cobrança conjunta existe pela API e aceita Pix ou cartão.
- Os avisos têm textos e transporte, mas nenhum modelo foi submetido ou ativado na Meta.
- O ensaio em homologação (#81) não foi executado e os pré-requisitos de Asaas sandbox, WhatsApp, agenda e acesso da arquiteta continuam pendentes.
- A revisão jurídica dos termos e do consentimento continua necessária.

Nenhuma cobrança real, nota fiscal, mensagem externa ou deploy foi executado.
