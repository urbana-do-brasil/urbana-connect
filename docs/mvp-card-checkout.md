# T03 — Comprar qualquer Decor com Pix ou cartão à vista

Recorte vertical do MVP 1.0 (#72): uma unidade de contratação de qualquer serviço
do catálogo aprovado — Decor Interiores, Decor Pintura, Decor Fachada ou Decor
Reforma — pode ser paga por Pix ou por cartão de crédito à vista em uma página
hospedada pelo Asaas. O briefing continua bloqueado até a confirmação integral
da cobrança correta.

## Fronteiras

- Serviço, ambiente e valor vêm do catálogo e da evidência de aceite já
  existentes. O cliente não envia valor, link, `customer` do Asaas nem dados de
  cartão.
- **Nenhum número de cartão, CVV, validade ou titular é coletado, transmitido
  ou armazenado pela aplicação ou pelo WhatsApp.** O cartão é digitado somente
  na página hospedada do Asaas. O modelo persistido guarda apenas o id do
  checkout, a URL hospedada, o valor e a referência interna.
- O cartão é **à vista** (`chargeTypes: DETACHED`). Parcelamento, recorrência,
  boleto e outros meios continuam fora do escopo.
- **Nota histórica do recorte T03:** na entrega original, a cobrança conjunta
  do T02 permanecia exclusivamente Pix e este recorte não criava um checkout
  multicartão nem alterava aquela cobrança. O fluxo atual aceita Pix e cartão
  à vista também na cobrança conjunta, conforme descrito em
  `docs/mvp-joint-charge.md` e `docs/mvp-69-status-implementacao.md`; a
  validação em homologação/Sandbox e as aprovações externas continuam
  pendentes, sem que esta nota as atribua.
- O T01 continua válido: o endpoint legado
  `/api/poc/payments/pix-charges/{alias}` segue aceitando Pix sem corpo de
  requisição.

## Contrato oficial do Asaas (verificado em 2026-11-20)

- [Create new checkout](https://docs.asaas.com/reference/create-new-checkout):
  `POST /v3/checkouts`, com `billingTypes: ["CREDIT_CARD"]`,
  `chargeTypes: ["DETACHED"]`, `items`, `callback` e `externalReference`.
- [Checkout for Credit Card](https://docs.asaas.com/docs/checkout-for-credit-card):
  com `DETACHED`, o Checkout oferece um único pagamento no cartão; o pagador
  digita os dados na página do Asaas. `successUrl` não confirma pagamento.
- [Events for Checkout](https://docs.asaas.com/docs/checkout-events):
  `CHECKOUT_PAID` informa que o Checkout foi pago, mas não substitui a
  verificação do pagamento. `CHECKOUT_CANCELED` e `CHECKOUT_EXPIRED` não
  liberam nada.
- [List payments](https://docs.asaas.com/reference/list-payments): aceita o
  filtro `checkoutSession`, permitindo ler o pagamento vinculado ao Checkout.
- [Retrieve a single payment](https://docs.asaas.com/reference/retrieve-a-single-payment):
  o pagamento traz `checkoutSession`, `value`, `externalReference`,
  `billingType`, `status` e `deleted`.
- [Payment events](https://docs.asaas.com/docs/payment-events): o fluxo de
  cartão usa `PAYMENT_CONFIRMED` (valor capturado, saldo ainda não disponível)
  e depois `PAYMENT_RECEIVED` (valor disponível). `PAYMENT_AUTHORIZED` é apenas
  autorização; `PAYMENT_CREDIT_CARD_CAPTURE_REFUSED` e
  `PAYMENT_REPROVED_BY_RISK_ANALYSIS` são rejeições.

## Regras de liberação

1. `CHECKOUT_PAID` é apenas um gatilho. A aplicação consulta
   `GET /v3/payments?checkoutSession={id}` e exige um único pagamento com:
   `billingType=CREDIT_CARD`, `deleted=false`, valor exatamente igual ao preço
   aprovado da unidade, `externalReference` igual ao id interno da cobrança e
   status de captura/Recebimento (`CONFIRMED` ou `RECEIVED`).
2. `PENDING`, `AWAITING_RISK_ANALYSIS`, autorização isolada
   (`PAYMENT_AUTHORIZED`), recusa de captura, risco reprovado, `CHECKOUT_PAID`
   sem pagamento verificável, valor divergente, referência divergente ou meio
   divergente **não liberam** o briefing.
3. `PAYMENT_CONFIRMED` com cartão e valor/referência exatos também pode liberar
   diretamente, pois é o estado de captura documentado pelo Asaas. O evento de
   autorização nunca é aceito como captura.
4. A transição `AWAITING_PAYMENT -> RELEASED` é atômica. Eventos repetidos, do
   checkout ou do pagamento, não duplicam liberação, aviso ou atualização de
   painel. Falha transitória de consulta ao provedor pode ser reprocessada por
   reentrega idempotente do evento.
5. A confirmação financeira atualiza a projeção da conversa mesmo em
   atendimento humano, preservando `HUMAN`, handoff e retomada, sem enviar
   WhatsApp. O painel e o contrato de acesso do briefing não foram alterados.
6. Depois de criar uma cobrança para uma unidade, outro meio para os mesmos
   termos é recusado com conflito; não se cria uma segunda cobrança corrente
   nem se combina Pix com cartão na mesma unidade.

## Endpoints deste recorte

| Método | Path | Observação |
| --- | --- | --- |
| `POST` | `/api/poc/payments/unit-charges/{contactAlias}?method=PIX` | Demo/operador; Pix do T01 |
| `POST` | `/api/poc/payments/unit-charges/{contactAlias}?method=CARD` | Demo/operador; checkout hospedado à vista |
| `GET` | `/api/poc/payments/unit-charges/{contactAlias}` | Status, meio, revisão pendente e avisos |
| `POST` | `/api/poc/payments/pix-charges/{contactAlias}` | Compatibilidade T01; assume Pix |
| `POST` | `/api/payments/asaas/webhook` | Exige `ASAAS_ENABLED=true` e `asaas-access-token` |

O endpoint de demonstração lê apenas `method`, por query parameter ou corpo.
O corpo não possui campos de cartão; dados de cartão enviados por engano são
ignorados e não chegam ao serviço nem ao provedor.

## Configuração (default-off)

As mesmas variáveis do T01 permanecem; o padrão é sandbox e desligado.

| Variável | Default | Uso |
| --- | --- | --- |
| `ASAAS_ENABLED` | `false` | Liga checkout Pix/cartão, webhook e página |
| `ASAAS_BASE_URL` | `https://api-sandbox.asaas.com` | Sandbox oficial |
| `ASAAS_API_KEY` | vazio | Chave do sandbox, fornecida pelo ambiente |
| `ASAAS_CUSTOMER_ID` | vazio | Cliente Asaas de teste |
| `ASAAS_WEBHOOK_TOKEN` | vazio | Token `asaas-access-token` |
| `BRIEFING_BASE_URL` | `http://localhost:3000` | Ingress público local dos links e callbacks |
| `PAYMENTS_POC_API_ENABLED` | `false` | Habilita os endpoints de demonstração |
| `PAYMENTS_POC_API_TOKEN` | vazio | Bearer do endpoint de demonstração |

O webhook do Checkout deve ser cadastrado no Asaas para `CHECKOUT_PAID`,
`CHECKOUT_CANCELED` e `CHECKOUT_EXPIRED`, com o mesmo `authToken` do webhook de
pagamentos. Nenhuma credencial real é versionada.

## Catálogo e limites técnicos

- O valor é sempre o preço vigente de `ServiceCatalogItem`:
  Decor Interiores R$ 400,00; Decor Pintura R$ 250,00; Decor Fachada R$ 350,00;
  Decor Reforma R$ 450,00.
- As regras de área e escopo do catálogo continuam valendo: Interiores e
  Reforma atendem até 20 m² por ambiente; demandas estruturais, elétricas,
  hidráulicas, de gás, ART/RRT ou projeto legal dependem de avaliação da
  arquiteta e não ganham preço, meio de pagamento ou promessa nova neste
  recorte.
- Nenhum termo, preço, desconto ou meio de crédito adicional foi inventado.

## Evidência automatizada

```bash
cd apps/urbana-connect-api
./gradlew test --tests 'br.com.urbana.connect.application.payment.UnitCheckoutCatalogIntegrationTest'
./gradlew test --tests 'br.com.urbana.connect.infrastructure.payment.asaas.HttpAsaasPaymentGatewayTest'
./gradlew test
```

A integração usa MongoDB isolado em Testcontainers e um gateway Asaas fake.
Cobre os quatro serviços por cartão e por Pix, bloqueio antes da confirmação,
valor/referência/meio divergentes, pendência, autorização isolada, recusa de
captura, captura posterior, deduplicação sem novo aviso, conflito de meio na
mesma unidade, ausência de dados de cartão no corpo e confirmação durante
atendimento humano sem mensagem de saída. O adaptador HTTP é exercitado somente
contra `MockRestServiceServer`.

## Ensaio no sandbox (pendente de autorização)

Nenhuma conta, credencial ou API autenticada do Asaas foi acessada nesta
entrega. Para validar depois, usar apenas conta sandbox, cadastrar o webhook de
Checkout com o `authToken` de teste e conferir que:

1. o checkout de cartão é criado com um único item e o valor do catálogo;
2. a página do briefing continua bloqueada antes do pagamento;
3. cartão recusado, pendente ou apenas autorizado não libera;
4. `PAYMENT_CONFIRMED` ou `CHECKOUT_PAID` com pagamento `CONFIRMED`/`RECEIVED`,
   valor e referência exatos libera uma única vez;
5. nenhum dado de cartão aparece em logs, banco, WhatsApp ou resposta da API.

Nenhum dinheiro real deve ser movimentado.
