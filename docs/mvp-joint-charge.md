# T02 — Contratar vários itens em uma cobrança conjunta

Recorte vertical do MVP 1.0 (#71): o cliente reúne duas ou mais unidades de
contratação — cada uma com serviço, ambiente, valor e aceite próprios — em uma
única cobrança discriminada. A cobrança conjunta não funde os escopos, os
aceites, a evidência nem a liberação do briefing de cada unidade.

## Fronteiras

- O cliente ou operador informa apenas os identificadores opacos das
  apresentações de termos já aceitas. Serviço, ambiente, valor, resumo e
  evidência são reconstruídos pelo servidor a partir da evidência durável.
- Cada item guarda uma fotografia imutável do aceite: identificador da
  apresentação, recurso e versão dos termos, mensagem e evento de aceite, texto
  exato, data e versão da conversa. O histórico da cobrança substituída continua
  consultável.
- A cobrança é sempre PIX neste recorte. Cartão e demais meios ficam no T03
  (#72) e não são habilitados por esta implementação.
- A integração Asaas continua default-off. Sem `ASAAS_ENABLED=true` e sem o
  endpoint de demonstração habilitado, nenhum cliente HTTP é construído e
  nenhuma cobrança pode ser criada.

## Endpoints deste recorte

| Método | Path | Observação |
| --- | --- | --- |
| `POST` | `/api/poc/payments/joint-charges/{contactAlias}` | Exige Bearer do POC; recebe `termsPresentationIds` e `method=PIX` |
| `GET` | `/api/poc/payments/joint-charges/{contactAlias}` | Estado da cobrança atual |
| `GET` | `/api/poc/payments/joint-charges/{contactAlias}/history` | Histórico, incluindo cobranças substituídas e evidências por unidade |

Exemplo de entrada:

```json
{
  "termsPresentationIds": ["terms-sala", "terms-quarto"],
  "method": "PIX"
}
```

O valor total é a soma dos preços vigentes do catálogo para as unidades
aceitas. A descrição enviada ao Asaas discrimina cada serviço, ambiente e valor,
além do total. O identificador interno da cobrança é o `externalReference`.

## Regras de revisão e substituição

1. Sem aceite durável e atual para cada unidade, nenhuma cobrança é emitida.
2. Alterar itens antes do pagamento cria uma nova versão do resumo. É exigido
   aceite novo para **todas** as unidades da nova composição; uma apresentação
   aceita antes da criação da cobrança anterior não autoriza a revisão. Essa é
   uma escolha conservadora enquanto o aceite conjunto não tiver validação
   jurídica.
3. A cobrança anterior tem os itens e evidências preservados como histórico e é
   removida no provedor com `DELETE /v3/payments/{id}`. A remoção só é aceita
   como concluída quando o Asaas responde `deleted=true` para o mesmo `id`; um
   `404` é tratado como remoção idempotente já concluída.
4. Se a remoção da cobrança anterior falhar, a cobrança anterior é bloqueada
   como `REVIEW_REQUIRED`, a nova tentativa é compensada e o endpoint responde
   `CHARGE_CANCELLATION_REQUIRES_REVIEW`. Não se assume que a cobrança antiga
   deixou de ser pagável.
5. Se o Asaas confirmar pagamento da cobrança anterior, o valor e a data são
   registrados nela (`PAID_ON_SUPERSEDED`), o caso é marcado para regularização
   humana e a cobrança atual não é liberada. Nenhum estorno é solicitado.
6. Eventos repetidos usam o mesmo registro de deduplicação por `id` de evento e
   não repetem liberação, aviso ou atualização de painel.

### Contrato oficial de remoção do Asaas

Verificado na documentação pública em 2026-11-19:

- [Delete payment](https://docs.asaas.com/reference/delete-payment): remove uma
  cobrança ainda pagável via `DELETE /v3/payments/{id}`; resposta `200` com
  `{"deleted": true, "id": "..."}`.
- A própria documentação informa que a remoção **não** representa estorno,
  devolução ou chargeback de valores já pagos. Para valores recebidos, o fluxo
  é de estorno/regularização, que este recorte não automatiza.
- [Payment events](https://docs.asaas.com/docs/payment-events): `PAYMENT_DELETED`
  comunica a remoção; `PAYMENT_RECEIVED` continua sendo o evento terminal de
  confirmação Pix.

O contrato foi exercitado apenas contra um adaptador HTTP simulado
(`MockRestServiceServer`) e um provedor fake nos testes de integração. Nenhuma
conta, credencial ou API autenticada do Asaas foi acessada nesta entrega.

## Liberação por unidade e contrato com o briefing privado (#73)

- Cada item tem seu próprio token opaco de briefing (guardado apenas como hash),
  seu próprio `status`, `releasedAt` e, quando aplicável, motivo de revisão.
- A cobrança só é liberada quando o evento terminal do provedor confirma o valor
  integral e a referência exata da cobrança atual. A liberação é atômica e
  abrange todos os itens da cobrança; depois dela, cada item continua com sua
  própria evidência e seu próprio acesso.
- A assinatura pública existente `BriefingPageService.view(String token)` e o
  `BriefingPageController` permanecem inalterados e continuam atendendo o T01.
- Para o T04/#73, foi adicionado `BriefingPageService.access(String token)`, que
  devolve o token resolvido com `scope=JOINT_ITEM`, `chargeId`, `itemId`,
  `contractingUnitId`, `serviceType`, `environmentLabel`, `conversationId`,
  `contactId`, `termsPresentationId`, `released`, `reviewPending` e
  `releasedAt`. O T04 deve usar esse retorno para autorizar conteúdo e anexos da
  unidade correta, sem alterar o gate público.
- Este recorte não grava aviso de liberação nem dispara WhatsApp/e-mail. O
  evento financeiro atualiza a projeção da conversa mesmo quando ela está em
  `HUMAN`, preservando handoff e retomada, mas não faz envio automático.
- Assim como no T01, o token bruto do briefing só é devolvido na criação; o
  banco guarda apenas o hash. A entrega e a eventual recuperação do link
  continuam sendo responsabilidade do canal/T04, que deve usar o contrato de
  `access` para resolver a unidade.

## Configuração (default-off)

As mesmas variáveis do T01 continuam valendo:

| Variável | Default | Uso |
| --- | --- | --- |
| `ASAAS_ENABLED` | `false` | Liga o adaptador e os endpoints Asaas |
| `ASAAS_TRANSPORT` | `http` | `http` para sandbox; `fake` só em teste |
| `ASAAS_BASE_URL` | `https://api-sandbox.asaas.com` | Sandbox oficial |
| `ASAAS_API_KEY` | vazio | Chave fornecida pelo ambiente |
| `ASAAS_CUSTOMER_ID` | vazio | Cliente Asaas de teste |
| `ASAAS_WEBHOOK_TOKEN` | vazio | Token do webhook |
| `BRIEFING_BASE_URL` | `http://localhost:3000` | Ingress público local dos links opacos |
| `PAYMENTS_POC_API_ENABLED` | `false` | Habilita os endpoints de demonstração |
| `PAYMENTS_POC_API_TOKEN` | vazio | Bearer do endpoint de demonstração |

## Evidência automatizada

```bash
cd apps/urbana-connect-api
./gradlew test --tests 'br.com.urbana.connect.application.payment.JointChargeIntegrationTest'
./gradlew test --tests 'br.com.urbana.connect.domain.payment.model.JointChargeTest'
./gradlew test --tests 'br.com.urbana.connect.infrastructure.payment.asaas.HttpAsaasPaymentGatewayTest'
./gradlew test
```

A integração usa MongoDB isolado em Testcontainers e um gateway Asaas fake. Cobre:
duas unidades aceitas individualmente em uma cobrança discriminada, valor total,
descrição itemizada, bloqueio de cada página antes do pagamento, liberação por
evento terminal, deduplicação, revisão com aceite novo, remoção da cobrança
anterior no provedor, falha de remoção com revisão humana, pagamento tardio da
cobrança substituída sem liberar a nova e sem estorno, e confirmação financeira
durante atendimento humano sem mensagem de saída.

## Disponibilidade conversacional e dependências

O backend do T02 está disponível pela API autenticada de demonstração e reutiliza
a evidência durável de cada aceite. O caminho conversacional do Hermes continua
no recorte de uma unidade do T01. Isso é uma limitação explícita, não uma
aceitação implícita de várias unidades:

- `ReceptionConversation` vincula exatamente uma unidade de contratação, um
  serviço e um ambiente por vez.
- A [regra de produto do fluxo conversacional](mvp-decisoes-ceo.md#termos-multiambiente-e-avisos)
  já foi definida: um pedido em aberto, lista numerada, confirmação textual
  individual por item e novo resumo e aceites quando a composição ou o preço
  mudar antes do pagamento. A integração ao chat ainda não foi implementada.
- O T02 não trata um `Aceito` como aceite de outra unidade. Cada
  `termsPresentationId` da cobrança conjunta precisa ter sua própria evidência
  aceita e atual; o servidor rejeita a composição se qualquer unidade faltar.
- Até que essa conversa multiunidade seja implementada, o cliente que precisa de
  várias unidades deve ser atendido pelo fluxo operacional/API do T02, sem
  promessa de que o chat resolverá a composição sozinho.

**Status:** backend, evidência por unidade, cobrança discriminada e histórico
estão implementados e testados; a disponibilidade pelo chat permanece parcial
e depende da integração ao chat. O critério de aceite do T02 continua pendente
até que esse caminho seja implementado e validado.

### Exemplos para validar pelo chat

- Sala + quarto: a Urba mostra os dois itens e o total; aceitar apenas a sala
  não gera cobrança. Depois do aceite do quarto e da escolha do meio, gera uma
  cobrança discriminada com as duas unidades.
- Trocar ou remover um item depois do aceite muda o resumo e exige nova
  confirmação por item. Se já houver cobrança pendente, usar a substituição
  existente. Um pagamento tardio da cobrança anterior não libera o novo pedido.
- Se o pedido ficar com uma unidade antes de cobrar, usar o fluxo de uma
  unidade. Uma operação já iniciada deve continuar no fluxo de substituição
  correspondente, sem gerar uma segunda cobrança ativa para o mesmo pedido.
- O T02 atual só cobra via Pix. Para a jornada completa, reaproveitar o
  checkout hospedado do T03 para cartão à vista também na cobrança conjunta,
  mantendo a discriminação das unidades e a liberação após confirmação
  integral. Cobrir Pix e cartão no ensaio; não considerar cartão conjunto
  entregue apenas porque funciona para uma unidade.

## Decisões em aberto e limites

- A validação jurídica do aceite conjunto continua pendente; por isso o recorte
  mantém evidência individual e exige novo aceite por unidade em revisões.
- O valor é o preço vigente do catálogo no momento da criação. A evidência de
  termos existente não carrega o valor aceito; uma mudança de preço entre o
  aceite e a cobrança precisa ser tratada pelo catálogo/negócio.
- A remoção de cobrança anterior é uma operação do provedor; não há confirmação
  de que o Asaas sandbox real foi exercitado. A validação em sandbox continua
  sendo uma etapa separada, sem dinheiro real.
- Falhas de concorrência em revisões simultâneas não têm uma trava distribuída
  adicional neste recorte; o índice de cobrança atual e a chave de idempotência
  são as proteções existentes.
- O T01 (uma unidade) e este T02 (várias unidades) continuam sendo entradas
  separadas, com serviços e cobranças próprios. Um roteador conversacional que
  escolha entre eles para a mesma unidade ainda não faz parte deste recorte; o
  chamador não deve pedir as duas cobranças para o mesmo aceite.
- O endpoint de demonstração cria a cobrança a partir de evidências explícitas;
  a ferramenta conversacional do Hermes continua no fluxo de uma unidade do T01
  até que o roteamento multiunidade seja especificado.
