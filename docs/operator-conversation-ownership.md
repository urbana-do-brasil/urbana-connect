# Tomada de conversa e posse por pessoa autenticada (#136)

Contrato da tomada de conversa pela sessão individual do Connect, da proteção contra posse concorrente e da conciliação repetível de atendimentos legados sem responsável. A funcionalidade fica desligada por padrão e não depende da simulação Hermes para operar.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga a sessão individual e as rotas autenticadas. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel aceita nas escritas; comparação exata, sem caminho ou consulta |
| `OPERATOR_LEGACY_RECONCILIATION_ENABLED` | Liga o endpoint administrativo de conciliação. Padrão: `false`; exige também a sessão individual ligada |
| `OPERATOR_LEGACY_RECONCILIATION_TOKEN` | Credencial bearer própria do endpoint administrativo. Em branco, todas as requisições são recusadas |
| `OPERATOR_LEGACY_RECONCILIATION_PRINCIPAL_ID` | Identificador de ator registrado na auditoria da conciliação. Padrão: `legacy-reconciliation` |

A sessão individual continua usando o cookie `__Host-urbana-operator` descrito em [operator-identity.md](operator-identity.md).

## Endpoints

Todas as respostas usam `Cache-Control: no-store`. A autoridade vem exclusivamente do cookie de sessão; cabeçalhos, corpo ou parâmetros com identificador de pessoa enviados pelo navegador são ignorados. Os perfis permitidos são `CEO` e `ATTENDANT`; qualquer outro perfil ativo recebe `403 role_not_allowed`.

| Operação | Caminho | Respostas |
|---|---|---|
| Assumir conversa | `POST /api/operator/conversations/{contactId}/assume` | `200` com recibo; `400 invalid_contact`; `401 session_required`; `403 origin_not_allowed`; `403 role_not_allowed`; `404 NOT_FOUND`; `409 NOT_HUMAN`; `409 ALREADY_ASSUMED` |

### Proteção da escrita

A tomada exige o cabeçalho `Origin` exatamente igual a `OPERATOR_IDENTITY_ORIGIN`. Requisição sem `Origin` ou com outra origem recebe `403 origin_not_allowed` antes de qualquer alteração. A combinação de `SameSite=Strict`, cookie `__Host-` e validação de origem segue o padrão da C01.

O corpo da requisição, quando presente, não é usado para autoria. O autor é sempre a pessoa resolvida pela sessão no Connect.

### Regras de posse

- A conversa precisa existir (`404 NOT_FOUND`) e estar em modo `HUMAN` (`409 NOT_HUMAN`).
- A primeira tomada válida cria o registro em `reception_human_attendance` com `status=ASSUMED`, `operatorId` igual ao identificador interno da pessoa da sessão, `assumedAt` e `updatedAt` iguais ao horário do Connect. A inserção usa a chave única `_id` da conversa: em duas tomadas concorrentes, exatamente uma vence.
- Repetir a tomada pela mesma pessoa conserva `operatorId` e `assumedAt` e responde `200` com `"duplicate": true`. Cliques duplicados concorrentes da mesma pessoa resultam em uma criação e uma repetição idempotente.
- Outra pessoa autenticada, inclusive a CEO, pode consultar fila e histórico, mas recebe `409 ALREADY_ASSUMED` ao tentar assumir. A mesma regra vale para envio e devolução, que conferem `operatorId` da responsável nas tarefas seguintes; o contrato de envio está em [operator-conversation-messaging.md](operator-conversation-messaging.md).
- Registro legado `ASSUMED` sem `operatorId` não é considerado espera nem posse da pessoa atual: a tomada recebe `409 ALREADY_ASSUMED` até a conciliação devolvê-lo a `WAITING`.
- Saída explícita, sessão ausente, expirada ou revogada não removem o atendimento nem devolvem a conversa à Urba; a posse permanece com a responsável. Desativação de conta e liberação administrativa de conversa presa estão em [operator-conversation-release.md](operator-conversation-release.md).

O recibo `200` contém `contactId`, `status` (`ASSUMED`), `assumedAt` e `duplicate`.

### Isolamento do legado

Com `OPERATOR_IDENTITY_ENABLED=true`, o controlador e o serviço legados de token compartilhado continuam desligados e o token `Authorization: Bearer` antigo não acessa a tomada (resposta `401 session_required`). Com a identidade individual desligada, o fluxo legado existente permanece funcional quando `OPERATOR_PANEL_ENABLED=true` e `HERMES_POC_ENABLED=true` com o token compartilhado configurado.

## Conciliação de atendimentos legados

Atendimentos criados antes da atribuição por pessoa podem não ter `operatorId`. A conciliação é um endpoint administrativo isolado, desligado por padrão e autenticado por credencial bearer própria, distinta da sessão do painel e do token compartilhado legado.

```sh
curl -X POST \
  -H "Authorization: Bearer $OPERATOR_LEGACY_RECONCILIATION_TOKEN" \
  https://api.internal.example.test/api/operator/admin/legacy-attendance/reconcile
```

Respostas (sempre `Cache-Control: no-store`):

| Status | Corpo | Situação |
|---|---|---|
| `200` | `{"examined":1,"released":1,"skipped":0}` | Conciliação executada; contagens da chamada |
| `401` | `{"error":"admin_required"}` | Token ausente, inválido ou não configurado |
| `500` | `{"error":"reconcile_failed"}` | Falha genérica sem conteúdo de conversa |

O que a conciliação faz:

1. Busca registros de `reception_human_attendance` sem `operatorId` (campo ausente, nulo ou vazio).
2. Considera somente conversas existentes em modo `HUMAN`; registros de conversas fora do modo humano são ignorados e preservados.
3. Remove cada registro legado com uma operação condicional que só apaga se `operatorId` continuar ausente. A conversa volta a aparecer como `WAITING` na fila, sem responsável.
4. Não altera o documento da conversa (`mode`, `version`, motivo, contexto) nem o histórico em `reception_messages`.
5. É idempotente: repetir a chamada quando não há registros legados aplicáveis retorna `examined=0`, `released=0`, `skipped=0`. Registros já atribuídos a uma pessoa não são tocados.

A conciliação deve ser executada após a conferência da fila com a equipe e pode ser repetida com segurança antes de liberar a tomada das conversas legadas.

## Auditoria

Cada tomada registra um evento estruturado `event=operator_ownership` com `at` (horário do Connect), `action=assume`, `operatorId` da sessão, `conversationRef` igual ao `id` interno da conversa (ou `-` quando não encontrada) e `result` (`ok`, `idempotent`, `conflict`, `not_found`, `not_human` ou `error`).

Cada registro legado tratado registra `event=operator_attendance_reconcile` com `at`, `action=reconcile`, `operatorId` do ator administrativo, `conversationRef`, `result` (`released` ou `skipped_changed`), além de um evento `action=reconcile_summary` com `result` (`ok` ou `error`) e contagens `examined`, `released` e `skipped`.

Os eventos nunca copiam conteúdo ou text de mensagens, identificador ou nome de contato, e-mail, senha, hash, token, cookie ou cabeçalho forjado.

## Validação reproduzível

Testes de integração HTTP com MongoDB de teste em contêiner, sessão individual real e canal simulado por dublê, sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
  --tests '*OperatorConversation*' \
  --tests '*OperatorRead*' \
  --tests '*OperatorLegacy*' \
  --tests '*OperatorIdentityIntegrationTest' \
  --tests '*OperatorPanelControllerTest' \
  --tests '*OperatorPanelServiceTest' \
  --tests '*OperatorPanelConfigurationTest' \
  --tests '*MongoHumanAttendanceGatewayTest' \
  --tests '*OperatorOwnership*' \
  --offline --no-daemon
```

Resultado desta entrega em 23/12/2026: 46 testes executados, 46 aprovados, 0 falhas.

| Classe | Testes aprovados | Cobertura principal |
|---|---:|---|
| `OperatorConversationOwnershipIntegrationTest` | 9 | Concorrência real de duas tomadas com uma vencedora, repetição pela mesma pessoa e clique duplo concorrente, conflito para outra pessoa e para a CEO com consulta permitida, autoria pela sessão ignorando cabeçalho/corpo forjado, origem obrigatória, sessão ausente/expirada/encerrada sem devolver posse, perfil inválido, conversa fora do modo humano/contato inexistente/inválido, conciliação idempotente de legado preservando histórico e modo humano, auditoria sem conteúdo ou segredos, zero chamadas ao canal |
| `OperatorLegacyFunctionalIntegrationTest` | 1 | Fluxo legado com token compartilhado funcional com identidade individual desligada e controladores individual/reconciliação ausentes |
| `OperatorConversationReadIntegrationTest` | 5 | Regressão da consulta C03 com sessão individual |
| `OperatorReadDisabledIntegrationTest` | 1 | Regressão: identidade desligada não expõe rotas de consulta |
| `OperatorLegacyIsolationIntegrationTest` | 1 | Regressão: identidade ligada mantém o legado isolado |
| `OperatorIdentityIntegrationTest` | 6 | Regressão da sessão individual da C01 |
| `OperatorPanelControllerTest` | 7 | Regressão do painel legado com token compartilhado |
| `OperatorPanelServiceTest` | 13 | Regressão dos casos de uso legados |
| `OperatorPanelConfigurationTest` | 2 | Regressão da configuração condicional legada |
| `MongoHumanAttendanceGatewayTest` | 1 | Regressão do mapeamento de atendimento |

Os cenários usam apenas identificadores, e-mails e mensagens sintéticas de teste; nenhum dado pessoal ou credencial real é anexado.

## Devolução à Urba

A devolução da conversa para a Urba com confirmação de posse, idempotência vinculada à sessão e distinção entre retomada e entrega de mensagem proativa está em [operator-conversation-return.md](operator-conversation-return.md).
