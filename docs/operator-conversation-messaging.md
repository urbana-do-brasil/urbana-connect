# Envio de resposta do operador com sessão individual (#137)

Contrato do envio de uma resposta humana pelo painel autenticado pela sessão individual do Connect, da reserva idempotente antes do canal e da conciliação de resultados incertos. A funcionalidade fica desligada por padrão, funciona com a simulação Hermes desligada e nunca realiza envio externo nos testes.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga a sessão individual, as rotas autenticadas de consulta, posse e envio. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel aceita nas escritas; comparação exata, sem caminho ou consulta |

Não há nova variável de ambiente nesta entrega. A janela de atendimento do canal continua sendo de 24 horas contadas a partir da mensagem recebida mais recente do contato, conforme o fluxo existente. O cookie de sessão é o `__Host-urbana-operator` descrito em [operator-identity.md](operator-identity.md).

## Endpoint de envio

`POST /api/operator/conversations/{contactId}/messages`

Cabeçalhos obrigatórios:

- `Cookie: __Host-urbana-operator=<sessão válida>`
- `Origin: <OPERATOR_IDENTITY_ORIGIN>`
- `Idempotency-Key: <chave>` (aparada nas extremidades, não vazia, até 128 code points Unicode)
- `Content-Type: application/json`

Corpo JSON com o campo `text`:

```json
{"text":"Mensagem de exemplo"}
```

Campos adicionais no corpo (por exemplo, `operatorId` ou `authorId` forjados) são ignorados e nunca alteram a autoria. O autor é sempre o identificador interno da pessoa resolvida pela sessão; cabeçalhos como `X-Operator-Id`, o corpo, a URL ou o token compartilhado legado nunca decidem autoria. Os perfis aceitos são `CEO` e `ATTENDANT`, e a CEO segue a mesma regra de posse das demais pessoas.

### Texto útil e conteúdo original

Define-se **texto útil** como o texto do campo `text` depois de remover caracteres de espaço em branco nas extremidades (`Character.isWhitespace` ou `Character.isSpaceChar`, incluindo espaço comum, NBSP, tabulação e quebras de linha). Conta-se a quantidade de code points Unicode do trecho restante: são aceitos de 1 a 8.000 code points úteis. Texto nulo, vazio, só com espaços ou com mais de 8.000 code points úteis recebe `400 invalid_text`.

O conteúdo original, incluindo espaços nas extremidades, é preservado sem normalização/aparo no histórico canônico (`reception_messages.text`), na reserva idempotente e na resposta à repetição idempotente.

### Validações e ordem

1. `Origin` exatamente igual à origem configurada; caso contrário `403 origin_not_allowed`.
2. Sessão válida emitida pelo Connect; ausente, inválida, expirada ou encerrada recebe `401 session_required`.
3. Perfil `CEO` ou `ATTENDANT`; outro perfil ativo recebe `403 role_not_allowed`.
4. `contactId` no formato `[A-Za-z0-9:._-]{1,160}`; inválido recebe `400 invalid_contact`.
5. `Idempotency-Key` presente, não vazia e com até 128 code points; inválida recebe `400 invalid_idempotency_key`.
6. JSON bem formado, com o campo `text` textual e texto útil entre 1 e 8.000 code points; caso contrário `400 invalid_request` ou `400 invalid_text`.
7. Conversa existente (`404 NOT_FOUND`) e em modo `HUMAN` (`409 NOT_HUMAN`).
8. Registro de atendimento existente e responsável igual à pessoa da sessão: sem atendimento recebe `409 NOT_ASSUMED`; registro com outro responsável, inclusive a CEO ou registro legado sem `operatorId`, recebe `409 ALREADY_ASSUMED`.
9. Repetição da chave já reservada: confere vínculo de autor, contato, operação e conteúdo exato; divergência recebe `409 IDEMPOTENCY_CONFLICT`; repetição idêntica devolve o resultado registrado sem nova validação de janela e sem chamar o canal.
10. Existência de outra operação aberta (`RESERVED`, `SENDING` ou `PENDING`) para a conversa: novo envio manual com outra chave recebe `409 MESSAGE_PENDING`.
11. Destinatário/endereço resolvido no servidor; ausente ou em branco recebe `409 RECIPIENT_UNAVAILABLE`.
12. Janela do canal aberta no servidor para destinatário não sintético; encerrada recebe `409 WINDOW_CLOSED` sem chamar o canal.
13. Reserva durável da operação inserida antes da chamada ao canal, conforme a seção seguinte.

A verificação de posse, a checagem/reserva de idempotência, o despacho e o registro no histórico executam sob o bloqueio durável por conversa compartilhado com a liberação e a desativação da C07 (`OperatorConversationMutationGuard`/`OperatorConversationLock`). O bloqueio local por contato continua sendo a camada externa no processo; a ordem é sempre bloqueio local e depois bloqueio durável, enquanto liberação/desativação usam apenas o bloqueio durável, sem ciclo de espera.

Todas as respostas, inclusive erros, usam `Cache-Control: no-store`. Erros de validação de entrada usam `{"error":"codigo"}`; erros de domínio usam `{"code":"CODIGO","message":"texto"}`.

### Respostas

Sucesso e repetição idempotente respondem `200`:

```json
{
  "contactId": "poc:exemplo",
  "eventId": "urn:urbana:outbound:...",
  "status": "SENT",
  "duplicate": false,
  "message": "Mensagem enviada.",
  "text": "Mensagem de exemplo",
  "sentAt": "2026-12-23T12:00:00Z"
}
```

Na repetição idêntica, `status`, `eventId`, `text` e `sentAt` recuperam o resultado original e `duplicate` é `true`; nenhum novo envio nem nova mensagem no histórico é produzido. O `eventId` é determinístico por conversa e chave: `ReceptionEventIds.outbound("operator-message:" + chave, conversationId)`.

| Status | Código | Situação |
|---|---|---|
| `400` | `invalid_contact`, `invalid_idempotency_key`, `invalid_text`, `invalid_request` | Entrada inválida |
| `401` | `session_required` | Sem sessão individual válida |
| `403` | `origin_not_allowed`, `role_not_allowed` | Origem ou perfil recusados |
| `404` | `NOT_FOUND` | Conversa inexistente |
| `409` | `NOT_HUMAN` | Conversa fora do modo humano |
| `409` | `NOT_ASSUMED` | Conversa ainda sem pessoa responsável |
| `409` | `ALREADY_ASSUMED` | Outra pessoa (inclusive a CEO) é a responsável ou registro legado sem autor |
| `409` | `IDEMPOTENCY_CONFLICT` | Chave já vinculada a outro autor, contato, operação ou conteúdo |
| `409` | `WINDOW_CLOSED` | Janela de 24 horas do canal encerrada; canal não foi chamado |
| `409` | `RECIPIENT_UNAVAILABLE` | Sem endereço de canal válido; canal não foi chamado |
| `409` | `MESSAGE_PENDING` | Há operação pendente; conciliar antes de novo envio manual |
| `409` | `CONVERSATION_BUSY` | Outra operação manteve o bloqueio durável da conversa ocupado até o limite de espera; nada foi reservado nem enviado |
| `502` | `SEND_FAILED` | Canal recusou definitivamente antes do aceite; nada foi gravado no histórico |
| `502` | `SEND_PENDING` | Resultado incerto após possível aceite ou falha de rede; operação pendente e sem reenvio |

## Reserva idempotente e histórico canônico

As reservas ficam na coleção MongoDB `operator_message_operations`, com `_id` igual à chave de idempotência. Cada documento vincula:

- `actorId` (pessoa da sessão), `contactId`, `conversationId` e `action = SEND_MESSAGE`;
- `contentDigest` (SHA-256 do conteúdo exato em UTF-8), `text` original e `eventId` determinístico;
- estado (`RESERVED`, `SENDING`, `SENT`, `FAILED`, `PENDING`), código de falha e instantes de criação, tentativa, conclusão e conciliação.

A inserção usa a chave única do MongoDB: duas chamadas simultâneas com a mesma chave têm uma única vencedora e uma única chamada ao adaptador. Uma trava por contato no processo serializa chamadas da mesma conversa; a unicidade no banco protege instâncias distintas. A operação é inserida como `RESERVED`, migra condicionalmente para `SENDING` imediatamente antes da tentativa e só então o adaptador é chamado.

Transições:

- `RESERVED -> SENDING`: antes da chamada ao canal; se o processo cair depois disso, a reserva permanece durável.
- `SENDING -> SENT`: canal aceitou e a mensagem foi gravada no histórico canônico com `eventId` único.
- `SENDING -> FAILED`: recusa definitiva antes do aceite; nenhuma mensagem entra no histórico; repetir a mesma chave devolve `502 SEND_FAILED` sem nova chamada e um novo envio manual com outra chave é permitido.
- `SENDING -> PENDING`: falha incerta (rede, resposta incerta após possível aceite, falha ao persistir/confirmar o histórico). Nenhuma mensagem é gravada no histórico enquanto não confirmado, nenhum reenvio automático ocorre e a reserva sobrevive a falha/reinício.
- Operações `RESERVED`, `SENDING` ou `PENDING` são **abertas**: repetir a mesma chave consulta o histórico canônico e devolve `SENT` idempotente se a mensagem já existir; caso contrário devolve `502 SEND_PENDING` sem chamar o canal. Outra chave para a mesma conversa recebe `409 MESSAGE_PENDING`.

O histórico canônico é a coleção `reception_messages`, com mensagem `OUTBOUND`, `senderType = HUMAN`, `type = TEXT` e texto original. A gravação usa `appendIfAbsent` com `eventId` único e nunca duplica em repetição idempotente. O modo humano, a versão e o contexto da conversa não são alterados pelo envio. Contatos sintéticos (`poc:`) continuam gerando zero chamadas ao provedor e são registrados apenas no histórico local.

### Linearização com liberação e desativação

O bloqueio durável por conversa (`operator_conversation_locks`, com concessão curta de 30 segundos, liberada em `finally` e recuperável após expirar) é o mesmo usado por `release`, pela desativação de atendente e pela proteção reutilizável `OperatorConversationMutationGuard`. A tentativa de envio:

1. faz a checagem inicial de existência e modo `HUMAN` (para preservar `NOT_FOUND`/`NOT_HUMAN`);
2. adquire o bloqueio local por contato e depois o bloqueio durável da conversa;
3. relê a conversa e confirma, dentro do guard, que o atendimento continua `ASSUMED` com `operatorId` igual à pessoa da sessão;
4. só então executa a checagem/reserva de idempotência, valida destinatário/janela, chama o canal e grava/confirma o histórico — tudo ainda dentro do mesmo bloqueio durável;
5. a conciliação explícita (`/messages/reconcile`) usa o mesmo bloqueio e a mesma verificação de posse.

Consequências observáveis:

- se a resposta já está em curso com o bloqueio, a liberação/desativação aguarda a resposta terminar; a mensagem é registrada no histórico com o envio concluído e só depois o atendimento é liberado;
- se a liberação/desativação vence primeiro e remove o atendimento, a tentativa de envio recebe `409 NOT_ASSUMED`, sem chamar o canal, sem criar reserva para a nova chave e sem registrar mensagem no histórico;
- se o bloqueio durável permanecer ocupado além do limite de espera, o envio recebe `409 CONVERSATION_BUSY` sem efeitos colaterais;
- operações idempotentes já concluídas continuam recuperáveis enquanto a posse permanecer ativa; depois da liberação, a mesma requisição é tratada pela checagem de posse (`NOT_ASSUMED`).

## Canal, falhas e conciliação

O destinatário é resolvido por `reception_channel_addresses`; quando não há endereço e o contato é `poc:`, usa-se o identificador sintético local. Endereço real passa pela janela de 24 horas desde a última mensagem `INBOUND` do contato. Janela encerrada ou destinatário indisponível são verificados antes de qualquer reserva ou chamada ao adaptador.

Classificação das falhas do adaptador (`WhatsAppMessageGateway`):

- `ProviderMessageRejectedException` (ou `IllegalArgumentException` na cadeia de causas) representa recusa conhecida antes do aceite: estado `FAILED`, resposta `502 SEND_FAILED`, histórico inalterado.
- Qualquer outra `RuntimeException` (timeout, queda de rede, erro 5xx, resposta incerta ou falha local após a chamada) é resultado incerto: estado `PENDING`, resposta `502 SEND_PENDING`, histórico inalterado e bloqueio de novo envio manual até conciliação.

### Reconciliação explícita

`POST /api/operator/conversations/{contactId}/messages/reconcile`

Usa a mesma sessão individual, `Origin`, perfis e regra de responsável. O corpo aceita somente:

```json
{"idempotencyKey":"chave-da-operacao","outcome":"SENT"}
```

`outcome` aceita `SENT` ou `FAILED`. A operação deve pertencer à mesma pessoa, contato e conversa; caso contrário `409 IDEMPOTENCY_CONFLICT`; inexistente recebe `404 MESSAGE_NOT_FOUND`. A conciliação nunca chama o canal:

- `SENT`: grava a mensagem original no histórico canônico se ainda não existir (mesmo `eventId`) e marca `SENT`; responde `200` com `status = SENT` e o texto original. Repetir o mesmo `SENT` é idempotente (`duplicate = true`).
- `FAILED`: marca `FAILED` com código `RECONCILED_NOT_SENT`, não grava histórico e libera novo envio manual com outra chave; responde `200` com `status = FAILED`.
- Resultado contrário ao já resolvido recebe `409 ALREADY_RESOLVED`.

A conciliação implícita pelo histórico canônico também ocorre ao repetir a chave de uma operação aberta quando a mensagem já tiver sido gravada antes da queda do processo.

## Auditoria

Cada operação registra log estruturado `event=operator_message` com:

- `at` (horário do Connect), `action` (`send` ou `reconcile`), `operatorId` (identificador interno da sessão);
- `conversationRef` (identificador interno da conversa ou `-`), `eventRef` (identificador interno determinístico do evento ou `-`);
- `result` (`ok`, `duplicate`, `failed`, `pending`, `blocked_pending`, `idempotency_conflict`, `not_found`, `not_human`, `not_assumed`, `already_assumed`, `recipient_unavailable`, `window_closed`, `message_not_found`, `reconciled_sent`, `reconciled_failed`, `already_resolved`, `busy` ou `error`).

Os eventos nunca copiam conteúdo/texto de mensagem, `contactId`, telefone/endereço, nome, e-mail, senha, hash, token, cookie, chave de idempotência ou mensagem de exceção do provedor.

## Isolamento do legado e regressões

Com `OPERATOR_IDENTITY_ENABLED=true`, o controlador e o serviço legados de token compartilhado continuam desligados e o token `Authorization: Bearer` antigo recebe `401 session_required` também no envio. As novas rotas são liberadas no `SecurityConfig` somente dentro do bloco da identidade individual, onde o próprio controlador valida sessão, origem e perfil. Com a identidade desligada, o controlador e a configuração de mensagens não existem e o fluxo legado com `OPERATOR_PANEL_ENABLED=true`, `HERMES_POC_ENABLED=true` e token compartilhado permanece funcional.

As rotas e regras das tarefas C01 a C04 (sessão individual, contas, consulta de fila/histórico, posse, isolamento do legado e conciliação de atendimentos legados) permanecem inalteradas, assim como a liberação e a desativação da C07 descritas em [operator-conversation-release.md](operator-conversation-release.md). Documentos relacionados: [operator-identity.md](operator-identity.md), [operator-conversation-read.md](operator-conversation-read.md), [operator-conversation-ownership.md](operator-conversation-ownership.md) e [operator-conversation-release.md](operator-conversation-release.md).

## Validação reproduzível

Testes de integração HTTP com `MockMvc`, MongoDB de teste em contêiner (`mongo:6.0.5`) e `WhatsAppMessageGateway` substituído por dublê Mockito, sem envio externo e com dados sintéticos. Execute com Docker offline:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
  --tests '*OperatorConversationMessagingIntegrationTest' \
  --tests '*OperatorConversation*' \
  --tests '*OperatorAccounts*' \
  --tests '*OperatorIdentityIntegrationTest' \
  --tests '*OperatorPanelControllerTest' \
  --tests '*MongoHumanAttendanceGatewayTest' \
  --tests '*OperatorLegacy*' \
  --tests '*OperatorRead*' \
  --offline --no-daemon
```

Os 16 testes complementares do painel legado foram executados com o mesmo comando, trocando os filtros por `--tests '*OperatorPanelServiceTest' --tests '*OperatorPanelConfigurationTest' --tests '*OperatorPanelContextIntegrationTest'`.

### Cenários cobertos pelo novo teste

`OperatorConversationMessagingIntegrationTest` (12 testes):

1. texto vazio, só espaços (inclusive NBSP), 8.001 code points recusados; 8.000 code points aceitos; texto original com espaços preservado; chave ausente/em branco/129 code points recusadas; chave de 128 aceita; JSON inválido, campo desconhecido e corpo sem texto recusados; contagem exata de chamadas ao adaptador e histórico.
2. origem obrigatória, sessão individual, cookie inválido, token compartilhado legado recusado, perfil inválido recusado, autor derivado da sessão ignorando cabeçalho forjado, CEO atendendo como responsável.
3. conversa inexistente, fora do modo humano, sem responsável, posse de outra pessoa e posse da CEO recusadas com códigos coerentes, registro legado sem autor e contato inválido; zero reservas, histórico ou chamadas ao canal.
4. janela encerrada e destinatário indisponível sem chamar o canal nem reservar; contato sintético `poc:` registra histórico com zero chamadas ao provedor e mantém o modo humano.
5. envio único, histórico canônico e conteúdo original; repetição idêntica recupera resultado e conteúdo sem nova chamada mesmo após a janela encerrar; conteúdo divergente e reutilização da chave em outro contato geram `IDEMPOTENCY_CONFLICT`.
6. duas chamadas HTTP simultâneas com a mesma chave geram uma única chamada ao adaptador, uma resposta `duplicate=false` e uma `duplicate=true`, mesmo `eventId` e uma única mensagem no histórico.
7. falha definitiva antes do aceite (`ProviderMessageRejectedException`) gera `FAILED`, nenhuma mensagem no histórico, repetição sem nova chamada e novo envio manual permitido com outra chave.
8. falha incerta após possível aceite gera `PENDING`, bloqueia repetição com `SEND_PENDING` e novo envio com `MESSAGE_PENDING` sem chamar o canal; nova instância do serviço sobre o mesmo MongoDB (simulando reinício) mantém o bloqueio sem reenvio; conciliação `SENT` atualiza o histórico canônico e libera novo envio mantendo o total exato de chamadas.
9. conciliação `FAILED` de operação pendente não grava histórico, permite novo envio manual e mantém a chave antiga sem reenvio.
10. auditoria estruturada contém ator, referência interna de conversa, horário, ação e resultados, sem conteúdo, contato, endereço, e-mail, senha, hash, token, cookie ou chave de idempotência.
11. corrida entre resposta em curso e liberação individual da CEO pelo bloqueio durável compartilhado: a liberação aguarda a resposta terminar, a resposta retorna `SENT`, o histórico registra a mensagem uma única vez e só então a conversa é liberada para `WAITING`; uma tentativa posterior recebe `NOT_ASSUMED` sem chamar o canal.
12. liberação vencendo antes da resposta: o envio posterior recebe `NOT_ASSUMED`, sem chamada ao canal, sem reserva para a nova chave e sem registro no histórico, preservando o modo `HUMAN` e a versão da conversa.

### Resultado da execução

Execução em 23/12/2026, após a integração com a C07, com MongoDB de teste em contêiner e adaptador simulado, sem envio externo: **60 testes executados no comando principal, 60 aprovados, 0 falhas**, e **16 testes adicionais de regressão do painel legado, 16 aprovados, 0 falhas** (76 no total, todos aprovados). A suíte C07 relevante (`OperatorConversationReleaseIntegrationTest`, 5 testes) foi executada na mesma rodada e as corridas com liberação também são cobertas em `OperatorConversationMessagingIntegrationTest` (testes 11 e 12).

| Classe | Testes aprovados | Cobertura principal |
|---|---:|---|
| `OperatorConversationMessagingIntegrationTest` | 12 | Envio, validação, idempotência, concorrência, janela/destinatário, falhas e conciliação, histórico, auditoria e linearização com liberação |
| `OperatorConversationReleaseIntegrationTest` | 5 | Regressão C07 de desativação, liberação individual e bloqueio compartilhado |
| `OperatorConversationOwnershipIntegrationTest` | 9 | Regressão C04 de posse e conciliação legada |
| `OperatorConversationReadIntegrationTest` | 5 | Regressão C03 de fila e histórico |
| `OperatorAccountsIntegrationTest` | 12 | Regressão C02 de contas |
| `OperatorIdentityIntegrationTest` | 6 | Regressão C01 de sessão individual |
| `OperatorPanelControllerTest` | 7 | Regressão do painel legado |
| `OperatorLegacyFunctionalIntegrationTest` | 1 | Legado funcional com identidade desligada |
| `OperatorLegacyIsolationIntegrationTest` | 1 | Legado isolado com identidade ligada |
| `OperatorReadDisabledIntegrationTest` | 1 | Identidade desligada não expõe consulta |
| `MongoHumanAttendanceGatewayTest` | 1 | Regressão do mapeamento de atendimento |
| `OperatorPanelServiceTest` | 13 | Regressão dos casos de uso legados |
| `OperatorPanelConfigurationTest` | 2 | Regressão da configuração condicional legada |
| `OperatorPanelContextIntegrationTest` | 1 | Regressão do contexto legado com MongoDB de teste |

Os cenários usam somente identificadores, contatos, endereços, e-mails e mensagens sintéticas de teste; nenhum dado pessoal ou credencial real é anexado.

A devolução da conversa para a Urba depois da resposta humana, com confirmação de posse própria, está em [operator-conversation-return.md](operator-conversation-return.md).
