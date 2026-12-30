# Canal oficial do WhatsApp pelo Hermes sem simulador (#142)

Em homologação, desligar o simulador (`HERMES_POC_ENABLED=false`) também
removia o atendimento pelo Hermes e a revisão fiscal. Este contrato separa a
recepção oficial do canal (`HERMES_CHANNEL_ENABLED`) do simulador local e
mantém a revisão fiscal disponível quando o Asaas está ativo.

## Configuração

| Variável | Propriedade | Uso |
|---|---|---|
| `HERMES_CHANNEL_ENABLED` | `hermes.channel.enabled` | Liga a recepção oficial pelo Hermes: webhook para o adaptador Hermes, sessões, orquestrador e ferramentas internas. Padrão: `false`. Não liga rotas, filas, workers nem dados fictícios do simulador. |
| `HERMES_POC_ENABLED` | `hermes.poc.enabled` | Modo simulador/local já existente. Além da recepção, liga as rotas `/api/poc/conversations/**`, workers, filas e lote do simulador e, apenas no perfil local `poc` fora de `hml`/`prod`, os dados fictícios do briefing. Padrão: `false` fora do perfil `poc`. |
| `ASAAS_ENABLED` | `urbana.payments.asaas.enabled` | Liga a integração Asaas Sandbox e, junto com a recepção (canal ou simulador), a revisão fiscal. |
| `URBANA_FINANCE_TOKEN` | `urbana.payments.finance-token` | Bearer exclusivo do financeiro para `/internal/finance/fiscal-reviews`. Vazio ou ausente recusa toda a fila com `403`. |
| `HERMES_INTERNAL_TOOL_TOKEN` | `hermes.sessions.internal-tool-token` | Bearer das ferramentas internas `/internal/poc/domain-tools/**`. Vazio ou ausente recusa todas as chamadas com `401`. |
| `WEBHOOK_INBOX_WORKER_ENABLED` | `webhook.inbox.worker.enabled` | Modo inbox isolado: confirma o webhook sem chamar Hermes, IA ou WhatsApp. É incompatível com `HERMES_CHANNEL_ENABLED=true` ou `HERMES_POC_ENABLED=true`; a aplicação recusa a inicialização. |
| `OPERATOR_IDENTITY_ENABLED` | `operator.identity.enabled` | Painel individual autenticado por sessão. Funciona com o canal oficial e com o simulador desligado. |
| `OPERATOR_PANEL_ENABLED` | `operator.panel.enabled` | Painel legado de token compartilhado. Só existe com `HERMES_POC_ENABLED=true` e `OPERATOR_IDENTITY_ENABLED=false`; o canal oficial sozinho nunca o abre. |

## Modos suportados

| `HERMES_CHANNEL_ENABLED` | `HERMES_POC_ENABLED` | `WEBHOOK_INBOX_WORKER_ENABLED` | Comportamento |
|---|---|---|---|
| `false` | `false` | `false` | Fluxo anterior do webhook (`ConversationFlowService`). Sem recepção Hermes, simulador ou revisão fiscal. |
| `true` | `false` | `false` | Canal oficial pelo Hermes, sem simulador. Revisão fiscal ligada se `ASAAS_ENABLED=true`. Painel individual funciona; painel legado permanece fechado. |
| `false` | `true` | `false` | Modo simulador/local anterior preservado, incluindo rotas, workers, filas e dados fictícios no perfil local. Revisão fiscal ligada se `ASAAS_ENABLED=true`. |
| `false` | `false` | `true` | Modo inbox: apenas confirma o webhook em `WebhookInbox`, sem saída externa. Não pode ser combinado com canal ou simulador; a aplicação recusa a inicialização com `HERMES_CHANNEL_ENABLED=true` ou `HERMES_POC_ENABLED=true`. |

Quando `HERMES_POC_ENABLED=true`, o comportamento anterior continua valendo:
o simulador também executa a pilha de recepção e pode abrir o painel legado
somente com `OPERATOR_PANEL_ENABLED=true`, `OPERATOR_IDENTITY_ENABLED=false` e
token compartilhado configurado.

## Segurança

- **Webhook**: no modo canal, o adaptador `HermesWebhookMessageHandler` envia a
  mensagem ao Hermes e publica somente a resposta concluída do turno. Com o
  Asaas ativo, o filtro de assinatura `X-Hub-Signature-256` continua obrigatório
  e rejeita o `POST /api/webhook` antes de qualquer efeito colateral sem o
  `WHATSAPP_APP_SECRET`.
- **Duplicidade**: o id da mensagem do provedor continua sendo o `eventId`
  canônico; repetições recebem `DUPLICATE` e não chamam o Hermes nem enviam uma
  segunda resposta.
- **Ferramentas internas**: `POST /internal/poc/domain-tools/**` continua com
  bearer próprio, principal fixo e validação de argumentos. Token ausente,
  inválido ou vazio é recusado antes de chamar o domínio.
- **Revisão fiscal**: `GET/POST /internal/finance/fiscal-reviews/**` exige o
  bearer exclusivo do financeiro em comparação de tempo constante. Credencial
  vazia, ausente, inválida ou divergente recebe `403` com `Cache-Control:
  no-store`; a rota não fica no host público do painel nem no receptor.
- **Simulador e dados fictícios**: rotas `/api/poc/conversations/**`,
  `ConversationSimulatorController`, ingress, worker, filas, lote,
  normalização de mídia, eventos pendentes e controladores de pagamento POC
  ficam ausentes quando apenas o canal está ligado. O briefing só usa dados
  fictícios com `HERMES_POC_ENABLED=true` no perfil local; em `hml` e `prod` o
  bloqueio de perfil continua valendo.
- **Painel legado**: `OperatorPanelController`, `OperatorPanelService` e as
  rotas de token compartilhado não são criados pelo canal oficial. Com a
  identidade individual ligada, o token comum recebe `401 session_required`.

## Ativação e reversão em homologação

No overlay Asaas (`hml/asaas/compose.asaas.yaml`), o canal é provisionado
explicitamente e pode ser revertido sem alterar a aplicação:

```yaml
HERMES_CHANNEL_ENABLED: ${HERMES_CHANNEL_ENABLED:-true}
HERMES_POC_ENABLED: 'false'
OPERATOR_PANEL_ENABLED: 'false'
OPERATOR_PANEL_API_TOKEN: ''
PAYMENTS_POC_API_ENABLED: 'false'
BRIEFING_POC_FIXTURES_ENABLED: 'false'
OPERATOR_LEGACY_RECONCILIATION_ENABLED: 'false'
```

1. **Ativação**: mantenha `HERMES_CHANNEL_ENABLED=true`, `HERMES_POC_ENABLED=false`,
   `OPERATOR_PANEL_ENABLED=false`, token comum vazio e conciliação legada
   desligada. Provisione `HERMES_API_SERVER_KEY`, `HERMES_INTERNAL_TOOL_TOKEN`
   e `URBANA_FINANCE_TOKEN` apenas na API pelos segredos do ambiente (o último
   é opcional: ausente mantém a fila fechada com `403`). Aplique o Compose e
   confirme `GET /api/v1/health` e `GET /api/v1/readiness`.
2. **Verificação**: envie uma mensagem autorizada no WhatsApp de homologação e
   confirme uma única resposta pelo Hermes; confira o painel individual e a
   transferência humana. Com o financeiro autorizado, consulte
   `GET /internal/finance/fiscal-reviews` com Asaas Sandbox e confirme `200`;
   sem bearer, com bearer inválido ou com token vazio, confirme `403`. Confirme
   rotas do simulador indisponíveis, ferramentas internas protegidas e painel
   legado ausente.
3. **Reversão**: defina `HERMES_CHANNEL_ENABLED=false` no arquivo de ambiente
   privado da stack e reaplique o mesmo overlay, preservando volumes, MongoDB e
   histórico. O webhook volta ao fluxo anterior sem reativar simulador, painel
   legado, token comum ou dados fictícios. Não use `down --volumes` nem remova
   coleções; mensagens já processadas continuam idempotentes.

A credencial `URBANA_FINANCE_TOKEN` não deve ser criada por script nem
copiada para o painel, URL, log ou evidência. Se o cofre de homologação não a
tiver, a fila fiscal permanece fechada (`403`) e a validação financeira fica
pendente até o provisionamento autorizado.

## Testes de regressão

- `HermesChannelIntegrationTest`: contexto real com `HERMES_CHANNEL_ENABLED=true`
  e `HERMES_POC_ENABLED=false`; webhook assinado roteado ao Hermes com uma única
  resposta sem saída externa e sem duplicar; fila fiscal autorizada/recusada;
  simulador, filas e controladores POC ausentes; ferramentas internas
  protegidas; painel individual funcional com login, fila, tomada, envio e
  devolução; token legado recusado.
- `WebhookControllerChannelRoutingTest`: seleção do adaptador Hermes somente
  com o canal ligado.
- `FiscalReviewControllerTest`: bearer válido, ausente, inválido e token
  configurado vazio.
- `OperatorPanelConfigurationTest`: painel legado não é criado pelo canal.
- `BriefingEndpointConfigurationTest`: canal oficial não habilita dados
  fictícios sem o simulador.
- Os testes anteriores de `HERMES_POC_ENABLED=true`, modo inbox
  (`WebhookControllerInboundOnlyTest`) e isolamento legado continuam valendo.
