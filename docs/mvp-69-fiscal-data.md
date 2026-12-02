# MVP #69 — Dados fiscais do pedido e reutilização do tomador no Asaas

**Recorte entregue:** prioridade 1 da retomada de #69. **Data:** 29/11/2026.
**Branch:** `feature/69-fiscal-multi`.

Este recorte implementa a decisão registrada em
[`mvp-decisoes-ceo.md`](mvp-decisoes-ceo.md#ficha-e-dados-fiscais) e a pesquisa
de [`mvp-69-pesquisa-integracao.md`](mvp-69-pesquisa-integracao.md#1-dados-fiscais-na-etapa-de-pagamento):
coletar os dados fiscais uma vez por pedido, depois dos aceites aplicáveis e
antes de gerar Pix ou link de cartão, validar o CPF/CNPJ e reutilizar o mesmo
tomador no Asaas. **Nenhuma nota fiscal é emitida automaticamente.**

## Ponto de coleta

- A coleta acontece em uma **página privada** (`GET /pagamento/dados-fiscais/{token}`),
  em um único bloco, no passo de pagamento, depois de o aceite atual dos termos
  estar registrado (`termsStatus=ACCEPTED` e `activeTermsConsentId` preenchido).
- A conversa recebe apenas o link opaco e um **código de confirmação de seis
  dígitos**, entregue em mensagem separada. O modelo não recebe CPF/CNPJ,
  e-mail nem endereço. O token é de uso único, expira e não é gravado em claro;
  o código é derivado do token por HMAC e não aparece na URL. Link e código são
  enviados pelo backend, sem passar pelo modelo nem pelo histórico persistido.
  Fora da janela do WhatsApp, a entrega automática fica indisponível.
- Homologação e produção exigem `PRIVATE_LINK_CODE_SECRET` explícito para
  ativar os links privados. No perfil local `poc`, sem configuração explícita,
  o segredo é temporário e reiniciar a API invalida os códigos emitidos.
- A coleta é por pedido — na implementação atual, a conversa que mantém o
  pedido em aberto. O mesmo perfil vale para todas as unidades e para a
  cobrança conjunta; não se pede novamente por ambiente.
- Se a conversa ainda não tem aceite, a coleta é recusada com
  `FISCAL_DATA_TOO_EARLY` e nenhuma chamada ao provedor é feita.
- A identidade fiscal é imutável por pedido. Um segundo envio idêntico é
  idempotente (`ALREADY_RECORDED`); um envio com identidade diferente é
  recusado com `FISCAL_DATA_LOCKED` e segue para revisão humana. Isso evita
  trocar o tomador de uma cobrança já criada.

## Dados e validação

| Campo | Regra |
| --- | --- |
| `personType` | `PF` ou `PJ`; inferido pelo tamanho do documento quando omitido |
| `name` | nome completo (PF) ou razão social (PJ), obrigatório |
| `taxId` | CPF com 11 ou CNPJ com 14 dígitos; aceita pontuação e guarda somente dígitos; valida dígitos verificadores e rejeita repetição |
| `email` | formato de e-mail válido, obrigatório |
| `postalCode` | CEP com 8 dígitos; aceita `00000-000` e guarda somente dígitos |
| `street`, `number`, `district`, `city`, `state` | obrigatórios; `state` é uma UF brasileira válida |
| `complement` | opcional |
| `country` | opcional; padrão `Brasil` |

O endereço é o do **tomador do serviço**, não o do ambiente nem o do titular
do cartão. O formulário de briefing não participa desta coleta e não recebe
dados fiscais.

## Reutilização no Asaas

- Antes de criar a cobrança, o backend busca o cliente por `cpfCnpj`
  (`GET /v3/customers?cpfCnpj=...&limit=100`).
- Se houver exatamente um cliente com o mesmo documento, ele é reutilizado.
- Se não houver, o cliente é criado (`POST /v3/customers`) com nome, documento,
  e-mail, tipo de pessoa e endereço completo.
- Mais de um cliente com o mesmo documento é ambíguo e falha fechado para
  revisão; o backend não escolhe um cadastro ao acaso.
- A resposta é conferida: o `id` deve existir e o documento devolvido deve ser
  o mesmo enviado.
- O id resolvido fica no perfil fiscal e é reutilizado pelas cobranças de uma
  unidade e pela cobrança conjunta. O `ASAAS_CUSTOMER_ID` configurado continua
  apenas como compatibilidade do fluxo legado; quando a coleta fiscal está
  ligada, ele não é usado.
- **Não há criação de nota fiscal, agendamento de NFS-e ou chamada de emissão
  neste recorte.** O processo fiscal existente da Urbana continua manual.

## Contratos

### Tool conversacional

`collect_fiscal_data` não aceita campos de negócio: abre o link privado e
retorna `status=PENDING`, `pageUrl` e `nextAction=COMPLETE_FISCAL_FORM`. O
backend resolve contato e conversa; nenhum dado fiscal entra no prompt, no
transcript ou no histórico do modelo. A página envia os dados diretamente ao
backend. `prepare_payment` recusa a criação da cobrança com
`FISCAL_DATA_REQUIRED`/`ASK_FOR_FISCAL_DATA` enquanto o perfil não existir.

### API de demonstração

`POST /api/poc/payments/fiscal-data/{contactAlias}` com o mesmo bloco e Bearer
do POC. Respostas: `201` no primeiro registro, `200` em repetição idêntica,
`409` para aceite ausente ou identidade já registrada, `400` para dados
inválidos e `503` quando o Asaas não estiver disponível. Se o provedor falhar
depois da validação, o perfil fiscal permanece registrado e a próxima
tentativa/cobrança retoma a resolução do cliente sem pedir os dados de novo. Os
endpoints de cobrança (`unit-charges`, `pix-charges` e `joint-charges`) recusam
a criação com `FISCAL_DATA_REQUIRED` até a coleta.

## Evidência automatizada

```bash
cd apps/urbana-connect-api
./gradlew test --tests 'br.com.urbana.connect.domain.payment.model.FiscalProfileTest'
./gradlew test --tests 'br.com.urbana.connect.application.payment.FiscalDataServiceTest'
./gradlew test --tests 'br.com.urbana.connect.application.payment.FiscalDataCheckoutIntegrationTest'
./gradlew test --tests 'br.com.urbana.connect.infrastructure.payment.asaas.HttpAsaasPaymentGatewayTest'
./gradlew test --tests 'br.com.urbana.connect.application.reception.tools.StatefulDomainToolServiceFiscalTest'
```

Os testes cobrem CPF/CNPJ, e-mail, CEP e UF; coleta só depois do aceite;
idempotência; bloqueio de identidade divergente; falha do provedor com
recuperação posterior; reutilização do cliente no Pix, no cartão e na cobrança
conjunta; ausência de cobrança antes do perfil; e ausência de criação de
cobrança/nota no passo fiscal. A integração usa MongoDB isolado em Testcontainers
e um gateway Asaas fake; nenhuma conta ou API real é acessada.

## Limites e pontos fora deste recorte

- **Formulários oficiais:** não foram alterados.
- **Consentimento de menores:** não foi alterado. O gate fiscal é a primeira
  implementação de `PaymentReadinessGate`; quando o consentimento entrar, ele
  deve compor a mesma checagem antes de `prepare_payment` e da criação da
  cobrança. A coleta fiscal não substitui esse aceite nem autoriza a cobrança
  por si só.
- **Prioridade 2 (compra multiambiente pelo chat):** não foi implementada neste
  recorte. Já estava pronto antes dele: a cobrança conjunta discriminada pela
  API, com Pix ou cartão à vista, uma cobrança corrente por contato, substituição
  com remoção no provedor e pagamento tardio da cobrança substituída registrado
  para revisão humana sem liberar a nova. Continua faltando:
  1. um pedido em aberto durável com lista numerada de pares serviço/ambiente,
     preços e total;
  2. adicionar, alterar e remover item por número, com pedido de esclarecimento
     em caso de ambiguidade;
  3. novo resumo e novo aceite por item depois de qualquer mudança de composição
     ou preço antes do pagamento, preservando o histórico;
  4. roteamento entre cobrança de uma unidade e cobrança conjunta quando o
     pedido passa de 1 para N ou de N para 1, incluindo o cancelamento ou a
     substituição da cobrança ativa anterior;
  5. ferramentas conversacionais e schema do plugin para essas operações;
  6. testes de ponta a ponta do caminho conversacional, incluindo pagamento de
     cobrança substituída.

  Nenhuma promessa de multiambiente pelo chat deve ser feita até esse fluxo
  existir. O backend de cobrança conjunta não substitui a composição
  conversacional.
- A validação em sandbox real do cadastro do tomador continua pendente e deve
  ser feita apenas com dados fictícios.

## Checkout Pix no ensaio local da #69

Depois dos aceites do pedido, a Urba entrega o endereço privado e o código em
duas mensagens da mesma conversa. No checkout, o cliente registra os dados
fiscais e em seguida solicita o Pix, sem trocar de página ou voltar ao chat.
O checkout não envia dados fiscais, código ou endereço privado ao modelo.

- O Pix mostra o QR Code e o código Copia e Cola da cobrança do pedido.
- A confirmação do pagamento continua sendo responsabilidade do Asaas. O
  checkout não libera o briefing, mesmo quando a cobrança já foi criada.
- O pedido precisa continuar na mesma revisão e com os aceites vigentes.
  Tentativas repetidas de gerar o Pix reutilizam a cobrança elegível.
- A página fiscal anterior permanece compatível com links já emitidos.
