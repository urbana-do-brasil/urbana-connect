# Devolução da conversa à Urba com confirmação de posse (#138)

Contrato da devolução de uma conversa em atendimento humano para a Urba pela sessão individual do Connect. A rota só confirma a transferência quando o Connect indica posse da Urba, separa essa confirmação da entrega de uma eventual mensagem proativa e mantém o atendimento humano quando a retomada é recusada, falha ou a conversa mudou. A funcionalidade fica desligada por padrão com `OPERATOR_IDENTITY_ENABLED=false`.

## Configuração e autenticação

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga a sessão individual, as rotas autenticadas e a devolução. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel aceita nas escritas; comparação exata, sem caminho ou consulta |

A rota funciona com `HERMES_POC_ENABLED=false` e `OPERATOR_PANEL_ENABLED=false`. Nesse modo o Connect mantém os clientes internos reais de sessão/retomada do Hermes e a leitura de fatos no MongoDB, sem ligar as rotas ou os workers da simulação. A sessão continua usando o cookie `__Host-urbana-operator` descrito em [operator-identity.md](operator-identity.md).

A autoridade vem exclusivamente da sessão resolvida pelo Connect: cabeçalhos como `X-Operator-Id`, corpo ou parâmetros nunca definem autoria. Os perfis permitidos são `CEO` e `ATTENDANT`, e a CEO segue exatamente a mesma regra de responsável das atendentes. Toda resposta, inclusive erros de validação e corpo malformado, usa `Cache-Control: no-store`.

## Endpoint

| Operação | Caminho | Cabeçalhos e corpo | Respostas |
|---|---|---|---|
| Devolver à Urba | `POST /api/operator/conversations/{contactId}/ownership/urba` | Cookie de sessão; `Origin` obrigatório; `Idempotency-Key` obrigatório, não vazio e com até 128 caracteres; corpo JSON somente com `{"expectedVersion": <inteiro >= 0>}` | `200` com recibo; `400 invalid_contact`, `invalid_idempotency_key` ou `invalid_request`; `401 session_required`; `403 origin_not_allowed` ou `role_not_allowed`; `404 NOT_FOUND`; `409 NOT_HUMAN`, `NOT_ASSUMED`, `ALREADY_ASSUMED`, `VERSION_CONFLICT`, `IDEMPOTENCY_CONFLICT`, `IDEMPOTENCY_IN_PROGRESS` ou `CONFLICT`; `502 RESULT_UNCERTAIN` |

`expectedVersion` precisa ser o número da versão exibida no histórico. Campo desconhecido, ausente, textual, fracionário ou negativo retorna `400 invalid_request`. Identificador de contato fora de `[A-Za-z0-9:._-]{1,160}` retorna `400 invalid_contact`.

### Regras de posse e versão

- A conversa precisa existir (`404 NOT_FOUND`) e estar em modo `HUMAN` (`409 NOT_HUMAN`).
- É preciso existir registro em `reception_human_attendance` com `operatorId` igual ao identificador interno da pessoa da sessão. Sem responsável, a resposta é `409 NOT_ASSUMED`; responsável diferente, inclusive registro legado sem `operatorId`, retorna `409 ALREADY_ASSUMED`.
- `expectedVersion` diferente da versão atual retorna `409 VERSION_CONFLICT` com `currentVersion` e o `conversation` atualizado (contexto e versão), sem alterar a conversa, sem retirar o atendimento da fila e sem chamar a retomada. O painel deve atualizar o estado e pedir nova confirmação.
- Se outra alteração ou outra devolução vencer a disputa em andamento, a transição usa compare-and-set de `version` no MongoDB e o lock durável por conversa (`operator_conversation_locks`), compartilhado com a liberação administrativa e a desativação. A disputa nunca sobrescreve a alteração concorrente: a conversa que não foi confirmada como Urba continua humana e o conflito de versão é devolvido para nova confirmação. Duas devoluções concorrentes com chaves diferentes produzem um único efeito, uma única chamada ao adaptador de retomada e, no máximo, uma entrega proativa; a perdedora retorna conflito sem repetir o canal. Se o lock não puder ser obtido no prazo, a resposta é `409 CONFLICT` sem efeitos.

### Recibo

Sucesso `200`:

```json
{
  "contactId": "contato-opaco",
  "ownership": "URBA",
  "status": "COMPLETED",
  "resumeId": "referencia-interna-da-retomada",
  "version": 6,
  "duplicate": false,
  "result": "confirmed",
  "proactiveMessage": {
    "status": "SENT",
    "delivered": true
  },
  "message": "A Urba assumiu a conversa."
}
```

`ownership` é `URBA` somente quando a transição persistiu `mode=AI` e `resumeStatus=COMPLETED`. Quando a retomada é recusada (`RETURN_TO_HUMAN`) ou falha de forma segura (`FAILED_SAFE`), a resposta é `200` com `ownership: "HUMAN"`, o `status` de retomada correspondente, `result: "resume_refused"` ou `"resume_failed"` e uma mensagem que explica que o atendimento continua humano; o registro de atendimento é preservado e a conversa continua na fila. O corpo nunca devolve texto de mensagem da conversa.

`proactiveMessage` é separado da confirmação de posse:

| `proactiveMessage.status` | Significado | `delivered` |
|---|---|---|
| `NOT_APPLICABLE` | A retomada não pediu mensagem proativa (decisão `WAIT`, recusa ou falha) | `false` |
| `SENT` | Posse da Urba confirmada e adaptador de canal aceitou a mensagem proativa | `true` |
| `SIMULATED` | Contato sintético `poc:` ou endereço simulado; nada foi enviado ao provedor | `false` |
| `SKIPPED_WINDOW_CLOSED` | A Urba pediu mensagem proativa, mas a janela de 24h estava fechada; a posse da Urba continua confirmada e nenhum registro outbound é fabricado | `false` |
| `SKIPPED_RECIPIENT_UNAVAILABLE` | Sem endereço de canal para o contato | `false` |
| `DELIVERY_FAILED` | O provedor recusou ou falhou após a retomada já confirmada | `false` |

## Idempotência vinculada à operação

Cada tentativa aceita é registrada na coleção `operator_conversation_returns` usando o resumo SHA-256 da chave como `_id` (a chave bruta não é persistida). O registro guarda ator, contato, conversa, ação `return_to_urba`, `expectedVersion`, estado (`RESERVED`/`COMPLETED`), resultado, referência interna da retomada, versão resultante, resultado da entrega proativa e horários. A chave fica vinculada a autor + contato + ação + versão esperada.

1. A reserva é inserida com chave única **antes** de acionar o adaptador de retomada ou o canal. Repetição idêntica de uma operação concluída devolve o mesmo recibo com `duplicate: true` sem chamar novamente o adaptador de retomada, o provedor de mensagem ou alterar a conversa.
2. Uso divergente da mesma chave — outro autor, contato, ação ou `expectedVersion` — retorna `409 IDEMPOTENCY_CONFLICT` sem efeitos colaterais.
3. Repetição enquanto a reserva ainda está `RESERVED` (por exemplo, processo interrompido no meio da chamada externa) retorna `409 IDEMPOTENCY_IN_PROGRESS` e não repete automaticamente a retomada nem a entrega.
4. Falha do adaptador de retomada mantém o atendimento humano com `FAILED_SAFE` e o resultado fica gravado na chave; repetir a mesma chave recupera esse resultado sem chamar o adaptador novamente. Falha do provedor na mensagem proativa é registrada como `DELIVERY_FAILED`, não desfaz a posse da Urba e também não é reenviada na repetição.
5. Falha inesperada com resultado incerto grava `UNCERTAIN` e responde `502 RESULT_UNCERTAIN`; a repetição da mesma chave devolve o mesmo resultado incerto sem reacionar o canal. Para tentar novamente após um resultado incerto é necessária conciliação manual com nova confirmação e nova chave.
6. Erros de validação anteriores à reserva (`400`, `401`, `403`, `404`, `NOT_HUMAN`, `NOT_ASSUMED`, `ALREADY_ASSUMED` e versão vencida detectada antes da reserva) não consomem a chave. Depois de uma tentativa reservada, porém, o par chave + versão permanece vinculado.

## Posse, fila e histórico

- O registro de atendimento só é removido com `deleteIfOwnedBy(conversa, ator)` depois de a transição para a Urba ser persistida com sucesso. Se a retomada for recusada, falhar ou houver conflito de versão, o atendimento humano e o responsável permanecem.
- A conversa não é apagada: o documento em `reception_conversations` passa a `mode=AI`, `resumeStatus=COMPLETED` e mantém o histórico canônico em `reception_messages`. O painel deixa de listar o contato porque a fila só considera conversas em modo `HUMAN`.
- Depois da retomada, uma nova mensagem do contato segue o fluxo normal da Urba em modo `AI`. Um novo encaminhamento humano feito pela Urba cria um modo `HUMAN` sem registro de atendimento, portanto aparece novamente como `WAITING` na fila, com o histórico anterior preservado, sem reabrir manualmente a automação.

## Auditoria

Cada ação registra log estruturado `event=operator_conversation_return` com:

- `at` (horário do Connect), `action=return_to_urba`, `operatorId` (ator da sessão), `conversationRef` (identificador interno da conversa ou `-`), `transition` (`HUMAN->URBA`, `HUMAN->HUMAN` ou `-`), `result` (`confirmed`, `already_urba`, `resume_refused`, `resume_failed`, `version_conflict`, `idempotent`, `idempotency_conflict`, `idempotency_in_progress`, `conflict`, `not_found`, `not_human`, `not_assumed`, `not_owner`, `uncertain`) e referência interna da retomada;
- o resultado da entrega proativa (`proactive=...`), separado do resultado da retomada.

Os eventos não copiam contato, nome, endereço, conteúdo de mensagens, e-mail, senha, hash, chave de idempotência, token, cookie ou cabeçalho forjado.

## Isolamento do legado e regressões

Com `OPERATOR_IDENTITY_ENABLED=true`, o controlador e o serviço legados de token compartilhado continuam ausentes/desligados; o token `Authorization: Bearer` antigo não acessa a devolução. Com a identidade desligada, o fluxo legado existente permanece funcional quando `OPERATOR_PANEL_ENABLED=true` e `HERMES_POC_ENABLED=true` com o token compartilhado configurado. A rota de envio `/messages` (C05) e a desativação/liberação de conversas (C07) não fazem parte do escopo da C06; seus contratos estão em [operator-conversation-messaging.md](operator-conversation-messaging.md) e [operator-conversation-release.md](operator-conversation-release.md), e a liberação/desativação compartilha o lock durável por conversa com a devolução.

## Validação reproduzível

Testes de integração HTTP com MongoDB de teste em contêiner (`mongo:6.0.5`), sessão individual real, adaptador de retomada simulado por dublê e `WhatsAppMessageGateway` simulado, sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
  --tests '*OperatorConversationReturnIntegrationTest' \
  --tests '*OperatorConversation*' \
  --tests '*OperatorAccounts*' \
  --tests '*OperatorIdentityIntegrationTest' \
  --tests '*OperatorPanelControllerTest' \
  --tests '*MongoHumanAttendanceGatewayTest' \
  --tests '*OperatorLegacy*' \
  --tests '*OperatorRead*' \
  --tests '*OperatorPanel*' \
  --offline --no-daemon
```

Resultado desta entrega em 23/12/2026: 16 testes de devolução executados, 16 aprovados, 0 falhas; na regressão completa das rotas de operador (C01–C07, incluindo C05/C07 integradas pela branch `integration/urbana-v1`), 92 testes executados, 92 aprovados, 0 falhas.

| Classe | Testes aprovados | Cobertura principal |
|---|---:|---|
| `OperatorConversationReturnIntegrationTest` | 16 | Devolução confirmada retira da fila e preserva histórico; repetição idempotente sem reacionar canal; uso divergente da chave; versão vencida e conflito concorrente; retomada recusada e falha segura mantêm o atendimento; distinção entre retomada confirmada e entrega proativa, incluindo janela fechada, falha do provedor, destinatário indisponível e contato sintético; disputa concorrente com efeito único; nova mensagem e novo encaminhamento criam nova espera com histórico; origem, sessão, perfil, corpo, chave e posse; CEO; auditoria sem conteúdo ou segredos; chamadas exatas aos adaptadores |
| `OperatorConversationMessagingIntegrationTest` | 12 | Regressão C05 integrada: envio idempotente, conciliação, concorrência e linearização com liberação |
| `OperatorConversationReleaseIntegrationTest` | 5 | Regressão C07 integrada: desativação, liberação administrativa e lock compartilhado |
| `OperatorConversationOwnershipIntegrationTest` | 9 | Regressão C04 da tomada de conversa e conciliação legada |
| `OperatorConversationReadIntegrationTest` | 5 | Regressão C03 de fila e histórico |
| `OperatorReadDisabledIntegrationTest` | 1 | Regressão C03 com identidade desligada |
| `OperatorLegacyIsolationIntegrationTest` | 1 | Regressão do isolamento legado com identidade ligada |
| `OperatorLegacyFunctionalIntegrationTest` | 1 | Regressão do legado funcional com identidade desligada |
| `OperatorIdentityIntegrationTest` | 6 | Regressão C01 da sessão individual |
| `OperatorAccountsIntegrationTest` | 12 | Regressão C02 de contas e equipe |
| `OperatorPanelControllerTest` | 7 | Regressão do controlador legado com token compartilhado |
| `OperatorPanelServiceTest` | 13 | Regressão dos casos de uso legados |
| `OperatorPanelConfigurationTest` | 2 | Regressão da configuração condicional legada |
| `MongoHumanAttendanceGatewayTest` | 1 | Regressão do mapeamento de atendimento |
| `OperatorPanelContextIntegrationTest` | 1 | Regressão do contexto legado com MongoDB de teste |

Os cenários usam apenas identificadores, e-mails, telefones e mensagens sintéticas de teste; nenhum dado pessoal ou credencial real é anexado.
