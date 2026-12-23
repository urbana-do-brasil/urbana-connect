# Desativação, reativação e liberação de conversas presas (#139)

Contrato da liberação administrativa de conversas no Connect: desativação de atendente libera cada conversa sob sua responsabilidade uma única vez para `WAITING`, e a CEO pode liberar individualmente uma conversa presa com justificativa. A liberação remove somente o registro de atendimento humano; **não devolve o cliente à Urba**, não altera o modo `HUMAN`, o histórico, a versão da conversa nem o estado de retomada.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga a sessão individual, as rotas de contas, a consulta e a liberação. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel exigida nas escritas (`Origin`), inclusive na liberação individual |

A liberação funciona com `HERMES_POC_ENABLED=false` e `OPERATOR_PANEL_ENABLED=false`. Com a identidade desligada nenhuma rota individual é exposta e o fluxo legado de token compartilhado permanece inalterado; com a identidade ligada o controlador legado continua desligado.

## Endpoints

Todas as respostas usam `Cache-Control: no-store`. A autoria vem exclusivamente do cookie de sessão `__Host-urbana-operator`; cabeçalhos, corpo ou parâmetros com identificador de pessoa enviados pelo navegador são ignorados.

| Operação | Caminho | Composição | Respostas |
|---|---|---|---|
| Desativar atendente e liberar conversas | `POST /api/operator/accounts/{id}/deactivate` | Sessão de CEO + `Origin`; sem corpo | `200` com a conta e `active=false` após concluir a liberação; `401 session_required`; `403 origin_not_allowed` ou `forbidden`; `404 account_not_found`; `409 ceo_protected` ou `account_already_inactive`; `500 {"error":"release_failed"}` se a liberação falhar parcialmente, preservando o trabalho durável para repetição |
| Reativar atendente | `POST /api/operator/accounts/{id}/reactivate` | Sessão de CEO + `Origin`; sem corpo | `200` com `active=true`; processa antes qualquer liberação pendente daquela conta; não cria sessão nem reemite código. Exige novo login |
| Liberar conversa presa | `POST /api/operator/conversations/{contactId}/release` | Sessão de CEO + `Origin`; `{"reason":"..."}` | `200` com `{"contactId":"...","status":"WAITING","releasedAt":"..."}`; `400 invalid_contact` ou `invalid_request`; `401 session_required`; `403 origin_not_allowed` ou `forbidden`; `404 {"code":"NOT_FOUND","message":"..."}`; `409 {"code":"NOT_HUMAN"|"NOT_ASSUMED"|"CONFLICT","message":"..."}` |

### Liberação individual

- Exige sessão válida com papel `CEO`; atendente ou outro papel recebe `403 forbidden` (registrado como tentativa negada). A autoria nunca vem do corpo ou de cabeçalho.
- `Origin` é obrigatório e comparado exatamente com `OPERATOR_IDENTITY_ORIGIN`; ausência ou origem divergente recebe `403 origin_not_allowed` antes de qualquer alteração.
- O contato precisa seguir `[A-Za-z0-9:._-]{1,160}` (`400 invalid_contact`), existir (`404 NOT_FOUND`), estar em modo `HUMAN` (`409 NOT_HUMAN`) e possuir atendimento `ASSUMED` (`409 NOT_ASSUMED`).
- O corpo aceita somente o campo `reason`, texto não vazio de até 500 caracteres após aparar espaços; corpo ausente, JSON inválido, campo desconhecido, motivo vazio ou longo demais retorna `400 invalid_request`.
- A operação remove somente o documento de atendimento da conversa. Mensagens, motivo de encaminhamento, contexto, modo `HUMAN`, `version` e `resumeStatus` permanecem iguais; nenhum chamado ao WhatsApp ou à retomada da Urba é feito. Repetir sobre a conversa já liberada retorna `409 NOT_ASSUMED`.
- A CEO não pode ser desativada nem reativada por estas rotas (`409 ceo_protected`), inclusive por ela mesma; a recuperação da CEO segue o procedimento administrativo restrito de [operator-identity.md](operator-identity.md).

### Desativação e estratégia durável

1. A conta é marcada como inativa e todas as sessões e o código pendente são revogados/invalidados como antes.
2. É criada ou reiniciada uma tarefa durável em `operator_account_releases` com chave `_id` igual ao identificador interno da conta, `status=PENDING`, ator, horário, tentativas e contadores.
3. Cada atendimento `ASSUMED` da conta é removido por uma operação condicional atômica (`_id` da conversa + `operatorId` da conta + `status=ASSUMED`) sob o bloqueio da conversa. Só quem efetivamente remove registra `result=released`; eventos repetidos ou já liberados não geram uma segunda liberação.
4. Se todas as conversas forem liberadas, a tarefa vira `COMPLETED` e a resposta `200` é devolvida. Se houver falha no meio do caminho, as conversas já removidas permanecem liberadas, a tarefa fica `PENDING` com o contador de tentativas, o erro é auditado (`result=error`) e a resposta é `500 release_failed` sem detalhes sensíveis.
5. Repetir `POST /api/operator/accounts/{id}/deactivate` para a conta já inativa primeiro retoma a tarefa pendente (ou procura atendimentos remanescentes da conta), conclui a liberação e só então responde `409 account_already_inactive`. Depois de concluída, repetições não liberam nem auditam novamente as mesmas conversas. Reativar também processa pendências antes de tornar a conta ativa.
6. A reativação não recria sessão: o cookie antigo continua inválido e a pessoa precisa fazer novo login.

A conversa não é alterada em nenhuma etapa: permanece em modo `HUMAN` (Urba pausada), com histórico e versão preservados, e passa a aparecer como `WAITING` na fila porque o atendimento foi removido. A retomada da Urba continua dependendo exclusivamente da operação própria da C06.

## Concorrência e integração com C05/C06

- `operator_conversation_locks` guarda uma concessão curta (30 segundos, liberada em `finally` e recuperável após expirar) por `id` interno da conversa. Desativação, liberação individual e a proteção reutilizável `OperatorConversationMutationGuard` compartilham o mesmo bloqueio.
- O bloqueio durável por conversa é reutilizado pela C05: antes de reservar e despachar uma resposta, `OperatorConversationMessagingService` executa a verificação de posse, a checagem/reserva de idempotência, a chamada ao canal e o registro/confirmação no histórico dentro de `OperatorConversationMutationGuard.withActiveOwnership(conversationId, operatorId, ...)` (o mesmo `OperatorConversationLock`), tanto no envio quanto na conciliação. A tentativa de resposta e uma liberação/desativação são linearizadas: ou a resposta termina antes da liberação, preservando o histórico dela, ou a liberação vence e a tentativa recebe `NOT_ASSUMED` sem registrar envio nem chamar o canal. Detalhes em [operator-conversation-messaging.md](operator-conversation-messaging.md). A C06 deve usar o mesmo bloqueio ao alterar posse/retomar.
- O registro de atendimento é apagado com condição atômica de proprietário/estado (e, na liberação individual, igualdade com o documento lido: proprietário, estado, `assumedAt` e `updatedAt`), impedindo apagar uma nova tomada feita depois da leitura. Se o bloqueio estiver ocupado além da espera, a liberação individual responde `409 CONFLICT` e a desativação mantém a tarefa `PENDING` para repetição.
- Sessões abertas são invalidadas na desativação: novas requisições com o cookie antigo recebem `401 session_required`; uma requisição que já havia obtido o bloqueio antes da liberação é tratada como anterior à desativação pela linearização acima.

## Auditoria

Eventos estruturados com logger `OperatorConversationReleaseService`:

```text
event=operator_conversation_release at=<horario> action=<acao> actorId=<id interno> subjectId=<id interno ou -> conversationRef=<id interno da conversa ou -> result=<resultado>
```

- Ações: `release_conversation` (individual), `account_deactivate` (uma linha por conversa efetivamente liberada ou alterada) e `account_deactivate_summary` (contagens `examined`, `released`, `skipped` e resultado `ok`/`error`).
- Resultados: `released`, `not_found`, `not_human`, `not_assumed`, `conflict`, `skipped_changed` e `error`.
- Tentativas negadas de perfil em `release` são registradas como `event=operator_identity action=release_conversation result=forbidden`.
- Nunca são copiados para o log: texto ou identificador de contato, conteúdo ou motivo de conversa, justificativa, e-mail, senha, hash, código, token, cookie ou cabeçalho forjado. A justificativa é validada, mas não é armazenada no log.

## Segurança de rota e gateway

`SecurityConfig` libera `POST /api/operator/conversations/*/release` para o controlador, que aplica origem, sessão, papel e validação próprios, somente quando `operator.identity.enabled=true`. A allowlist do gateway de homologação em outro repositório (`hml/panel-hml/Caddyfile.panel-gateway`) precisará incluir essa rota na integração/infra, além das rotas de sessão, contas e conversas já existentes. Nenhuma alteração foi feita fora deste repositório.

## Validação reproduzível

Testes de integração HTTP com MongoDB de teste em contêiner (`mongo:6.0.5`), sessão individual real, relógio controlado e `WhatsAppMessageGateway` simulado por dublê, sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
    --tests '*OperatorConversationReleaseIntegrationTest' \
    --tests '*OperatorConversation*' \
    --tests '*OperatorAccounts*' \
    --tests '*OperatorIdentityIntegrationTest' \
    --tests '*OperatorPanelControllerTest' \
    --tests '*MongoHumanAttendanceGatewayTest' \
    --tests '*OperatorLegacy*' \
    --tests '*OperatorRead*' \
    --offline --no-daemon
```

Cenários cobertos na nova suíte:

- desativação libera uma única vez cada conversa da atendente, preserva histórico, modo `HUMAN`, versão e Urba pausada; conversa de outra pessoa e conversa sem responsável não são tocadas;
- sessão aberta da atendente é invalidada, nova tentativa de login é recusada enquanto inativa e reativação exige novo login;
- liberação individual exige CEO, `Origin`, motivo válido e registra auditoria; recusa atendente, contato inválido/inexistente, conversa em modo `AI`, conversa `WAITING` e repetição;
- desativação da própria CEO e alvos inválidos são recusados sem alterar estado;
- falha parcial após liberar uma conversa retorna `release_failed`, mantém tarefa durável `PENDING`, e a repetição recupera as restantes liberando cada conversa exatamente uma vez na auditoria;
- tentativa de resposta concorrente é serializada com desativação pelo bloqueio da conversa (a resposta em curso termina antes e a liberação espera), e depois da liberação a resposta é recusada com `NOT_ASSUMED` sem registrar mensagem;
- auditoria contém ator, referência interna, horário e resultado sem conteúdo, contato, motivo, e-mail, senha, hash, token ou cabeçalho forjado; zero interações com o canal.

Resultado desta entrega em 23/12/2026: **48 testes executados, 48 aprovados, 0 falhas** (incluindo a regressão C01-C04 e a nova suíte C07).

| Classe | Testes aprovados | Cobertura principal |
|---|---:|---|
| `OperatorConversationReleaseIntegrationTest` | 5 | Desativação com liberação única e preservação de histórico/modo humano/versão; sessão aberta invalidada e reativação exigindo novo login; liberação individual só para CEO com `Origin`, motivo válido, recusas e auditoria; proteção da CEO e alvos inválidos; falha parcial com tarefa durável e recuperação na repetição; concorrência com tentativa de resposta serializada pelo bloqueio; auditoria sem conteúdo/segredos e zero chamadas ao canal |
| `OperatorConversationOwnershipIntegrationTest` | 9 | Regressão C04 de tomada concorrente, idempotência, conflitos, sessão, conciliação legada e auditoria |
| `OperatorConversationReadIntegrationTest` | 5 | Regressão C03 de fila e histórico autenticados |
| `OperatorAccountsIntegrationTest` | 12 | Regressão C02 de contas, primeiro acesso, sessões, proteção da CEO e auditoria |
| `OperatorIdentityIntegrationTest` | 6 | Regressão C01 de login, sessão, expiração e inicialização |
| `OperatorPanelControllerTest` | 7 | Regressão do painel legado com token compartilhado |
| `OperatorLegacyFunctionalIntegrationTest` | 1 | Regressão: legado funcional com identidade individual desligada |
| `OperatorLegacyIsolationIntegrationTest` | 1 | Regressão: legado isolado com identidade individual ligada |
| `OperatorReadDisabledIntegrationTest` | 1 | Regressão: rotas individuais ausentes com identidade desligada |
| `MongoHumanAttendanceGatewayTest` | 1 | Regressão do mapeamento de atendimento |

Os cenários usam apenas identificadores, e-mails, motivos e mensagens sintéticas de teste; nenhum dado pessoal ou credencial real é anexado.

A devolução normal da conversa responsável para a Urba, distinta da liberação administrativa, está em [operator-conversation-return.md](operator-conversation-return.md).
