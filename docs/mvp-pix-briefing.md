# T01 — Briefing liberado após Pix confirmado

Recorte vertical do MVP 1.0 (#70): uma Decor para um ambiente, aceite individual
dos termos e cobrança Pix criada pelo servidor. A página inicial do briefing
continua bloqueada até o Asaas confirmar o valor integral da cobrança atual.

O T03 (#72) estende a mesma unidade para qualquer Decor e acrescenta cartão de
crédito à vista em página hospedada pelo Asaas, sem alterar este fluxo Pix. Ver
[`mvp-card-checkout.md`](mvp-card-checkout.md).

## Fronteiras

- O servidor é o único criador da cobrança. O cliente não envia valor, link,
  `customer` do Asaas nem identificador de cobrança.
- A cobrança nasce do aceite atual: `TermsAcceptanceUseCase` confirma a evidência
  durável e o resumo/termos vigentes da unidade de contratação.
- A liberação é decidida pelo evento do provedor, não por comprovante, mídia,
  estado pendente ou valor divergente.
- O formulário, rascunho e anexos continuam no T04. A página deste recorte não
  contém conteúdo de briefing, `<form>`, `<input>` ou upload.

## Configuração (default-off)

Nenhuma credencial real é versionada. A integração só existe quando habilitada
explicitamente; sem isso o fluxo legado de comprovante permanece disponível.

| Variável | Default | Uso |
| --- | --- | --- |
| `ASAAS_ENABLED` | `false` | Liga o adaptador e os endpoints Asaas |
| `ASAAS_TRANSPORT` | `http` | `http` para o sandbox; `fake` é usado só em teste |
| `ASAAS_BASE_URL` | `https://api-sandbox.asaas.com` | Sandbox oficial |
| `ASAAS_API_KEY` | vazio | Chave do sandbox, fornecida pelo ambiente |
| `ASAAS_CUSTOMER_ID` | vazio | Cliente Asaas de teste associado à cobrança |
| `ASAAS_WEBHOOK_TOKEN` | vazio | Token do webhook; enviado em `asaas-access-token` |
| `BRIEFING_BASE_URL` | `http://localhost:3000` | Ingress público local do link opaco; use HTTPS público no sandbox |
| `PAYMENTS_POC_API_ENABLED` | `false` | Habilita o endpoint de demonstração |
| `PAYMENTS_POC_API_TOKEN` | vazio | Bearer do endpoint de demonstração |

O endpoint de demonstração não é uma porta de produção: a conversa usa o mesmo
`PixCheckoutService` por meio da ferramenta `prepare_payment`.

## Endpoints deste recorte

| Método | Path | Observação |
| --- | --- | --- |
| `POST` | `/api/poc/payments/pix-charges/{contactAlias}` | Demo/operador; exige Bearer e termos aceitos |
| `GET` | `/api/poc/payments/pix-charges/{contactAlias}` | Status, revisão pendente e aviso registrado |
| `POST` | `/api/payments/asaas/webhook` | Só existe com `ASAAS_ENABLED=true`; valida `asaas-access-token` |
| `GET` | `/briefing/{token}` | Página mínima; 423 bloqueado, 200 após liberação |

## Regras de liberação

1. O evento é persistido por `id` antes da regra de negócio. Reentrega do mesmo
   `id` responde 200 e não repete nada.
2. A cobrança é localizada pelo `payment.id` do Asaas. Cobrança desconhecida não
   libera nada.
3. Só `PAYMENT_RECEIVED` com `status=RECEIVED`, `billingType=PIX` e
   `deleted=false` é terminal para Pix. `PENDING`, `CONFIRMED` (estado
   precautelar documentado pelo Asaas) e comprovante não liberam.
4. O `externalReference` precisa ser o id interno da cobrança, o valor precisa
   ser exatamente o preço aprovado do catálogo e a cobrança precisa ser a atual
   da unidade.
5. Cobrança paga depois de substituída é registrada como
   `PAID_ON_SUPERSEDED`, sinaliza revisão humana e não libera a página atual.
   Valor divergente, referência errada ou meio diferente também sinalizam
   revisão sem liberar.
6. A transição de liberação é atômica (`AWAITING_PAYMENT -> RELEASED`). O aviso
   (`briefing_release_notices`) tem chave única por cobrança; a entrega externa
   fica para o canal/T04 e não é feita neste recorte.
7. Se a conversa já estiver em atendimento humano, a confirmação financeira
   atualiza o status de pagamento da unidade atual no painel, mas preserva
   `HUMAN`, o motivo do encaminhamento e o estado de retomada. O webhook não
   envia WhatsApp nem mensagem ao cliente.

## Recuperação reativa do localizador

Depois da liberação, o cliente pode pedir o link novamente pelo WhatsApp. O
backend reconhece apenas pedidos explícitos (`link do briefing`, `reenviar
link`, `perdi o link`, `como acesso o briefing`) e resolve a unidade da conversa.
Ele envia o localizador por texto livre como resposta ao inbound, sem modelo
pago e sem chamar a IA.

- O link bruto não entra no histórico enviado ao Hermes, no ledger de
  ferramentas nem em logs. O turno e o transcript guardam apenas o registro
  redigido de que o link foi reenviado.
- Se o localizador cifrado do T09 existir, ele é reutilizado e a cópia durável
  continua consistente. Sem essa cópia, um novo token é gerado, gravado apenas
  como hash na cobrança e o token anterior deixa de resolver. O acesso continua
  exigindo o desafio pelo WhatsApp da contratação.
- Unidade não liberada, conversa sob atendimento humano, saldo de inferência
  esgotado ou unidade com tombstone de expurgo `DISPOSING`/`DISPOSED` não geram
  link nem resposta automática. O tombstone é consultado antes e depois da
  gravação; uma corrida restaura o hash anterior e apaga o localizador daquela
  unidade, sem tocar nas demais.
- No canal WhatsApp real, o link é enviado na resposta ao inbound. No ingresso
  sintético da POC, a projeção mostra apenas o registro redigido; o link bruto
  não é persistido no transcript para não entrar no contexto do modelo. O
  caminho de produção é coberto com gateway de WhatsApp falso nos testes.
- O T02 usa o mesmo caminho por unidade: um item liberado pode ser reenviado
  sem alterar o hash nem o estado dos demais itens.

## Demonstração local da página

Com o aceite já registrado no fluxo de recepção e o endpoint de demonstração
habilitado, a cobrança e o link opaco podem ser obtidos sem expor valor ou
`customer` ao cliente:

```bash
curl -sS -X POST \
  -H "Authorization: Bearer $PAYMENTS_POC_API_TOKEN" \
  "http://localhost:8081/api/poc/payments/pix-charges/ana"
```

A resposta traz `briefingUrl`. Antes da confirmação, abrir esse link devolve
HTTP 423 com a página bloqueada. Depois de um evento `PAYMENT_RECEIVED`
`RECEIVED`/`PIX` com valor e `externalReference` exatos, a mesma URL passa a
devolver HTTP 200 com a página mínima e sem formulário. Repetir o mesmo evento
não cria outro aviso; o `GET` de status expõe `noticeCount`.

## Evidência automatizada

```bash
cd apps/urbana-connect-api
./gradlew test --tests 'br.com.urbana.connect.application.payment.PixBriefingIntegrationTest'
./gradlew test --tests 'br.com.urbana.connect.infrastructure.payment.asaas.HttpAsaasPaymentGatewayTest'
./gradlew test
```

O teste de integração usa MongoDB isolado em Testcontainers e um gateway Asaas
simulado. Ele cobre: ausência de aceite, termos substituídos, criação única,
página bloqueada, evento pendente, valor divergente, referência errada, meio
diferente, token de origem inválido, evento repetido sem duplicar liberação ou
aviso e pagamento de cobrança substituída.

## Ensaio no sandbox (pendente de autorização)

O contrato HTTP foi implementado conforme a documentação oficial:

- [Criar cobrança](https://docs.asaas.com/reference/create-new-payment)
- [QR Code Pix](https://docs.asaas.com/reference/get-qr-code-for-pix-payments)
- [Webhooks](https://docs.asaas.com/docs/about-webhooks)
- [Idempotência de webhooks](https://docs.asaas.com/docs/how-to-implement-idempotence-in-webhooks)

O ensaio real no sandbox não foi executado nesta entrega: não havia conta
autorizada nem credenciais disponíveis, e o recorte proíbe acesso autenticado ao
provedor. Para validar depois, usar apenas conta sandbox, cadastrar o webhook
com o `authToken` de teste e o evento `PAYMENT_RECEIVED`, e conferir que a
página muda de 423 para 200 somente com o Pix integral da cobrança atual. Nenhum
dinheiro real deve ser movimentado.
