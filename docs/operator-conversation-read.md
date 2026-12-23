# Consulta da fila e do histórico com sessão individual (#135)

Contrato das rotas de consulta do painel autenticadas pela sessão individual do Connect. A funcionalidade fica desligada por padrão e não depende da simulação Hermes para operar.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga a sessão individual e as rotas de consulta autenticadas. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel usada no login e nas escritas de sessão |

As rotas funcionam com `HERMES_POC_ENABLED=false` e `OPERATOR_PANEL_ENABLED=false`. Quando `OPERATOR_IDENTITY_ENABLED=true`, o controlador e o serviço legados de token compartilhado ficam desligados: o token `Authorization: Bearer` antigo não lê estas rotas. Quando a identidade está desligada, nenhuma rota de consulta é exposta (resposta 4xx do Spring Security). O legado continua isolado e só existe com `OPERATOR_PANEL_ENABLED=true`, `HERMES_POC_ENABLED=true` e `OPERATOR_IDENTITY_ENABLED=false`.

## Endpoints

Todas as respostas usam `Cache-Control: no-store`. A autoridade vem do cookie de sessão `__Host-urbana-operator` descrito em [operator-identity.md](operator-identity.md); nenhum cabeçalho ou parâmetro de pessoa é aceito como autoria. Os perfis permitidos são `CEO` e `ATTENDANT`; qualquer outro perfil ativo recebe `403 role_not_allowed`.

| Operação | Caminho | Respostas |
|---|---|---|
| Listar fila | `GET /api/operator/conversations` | `200` com `conversations` e `waitingCount`; `401 session_required`; `403 role_not_allowed` |
| Ler histórico | `GET /api/operator/conversations/{contactId}` | `200` com contexto, versão e mensagens; `400 invalid_contact`; `401 session_required`; `403 role_not_allowed`; `404 NOT_FOUND`; `409 NOT_HUMAN` |

### Fila

Somente conversas em modo `HUMAN` aparecem. Cada item contém:

- `contactId`, `status` (`WAITING` ou `ASSUMED`), `reason`, `serviceType`, `commercialStage`, `paymentStatus`
- `updatedAt`, `assumedAt`, `version`
- `responsible`: `null` quando não há responsável identificável; caso contrário `{ "name": "..." | null, "maskedReference": "op_****1234" }`

`waitingCount` conta os itens `WAITING` da mesma fila. A ordem é: aguardando primeiro, depois `updatedAt` crescente e `contactId` como desempate. Consultar a fila não renova a inatividade da sessão.

### Histórico

A resposta contém `contactId`, `ownership` (`HUMAN`), `status`, `assumedAt`, `responsible`, `version`, `conversation` (contexto e versão atuais) e `messages`. As mensagens são ordenadas por `createdAt` e, em empate, por `eventId` crescente.

Contato que saiu do modo humano não aparece na fila e recebe `409 NOT_HUMAN` no detalhe, mesmo que exista registro antigo de atendimento. Contato inexistente recebe `404 NOT_FOUND`. Identificador de contato fora de `[A-Za-z0-9:._-]{1,160}` recebe `400 invalid_contact`.

## Responsável e registros antigos

O responsável é derivado do campo opcional `operatorId` em `reception_human_attendance`:

- nome disponível: consulta apenas o campo `name` da conta em `operator_accounts` e devolve `responsible.name`;
- nome ausente ou conta inexistente: `responsible.name` fica `null` e `responsible.maskedReference` usa `op_****` mais os quatro últimos caracteres do identificador interno, nunca o identificador completo;
- registro antigo sem `operatorId`: permanece `ASSUMED`, sem autor, com `responsible: null`, sem falha de leitura.

O campo `operatorId` foi acrescentado de forma aditiva ao domínio e ao documento de atendimento. A C03 apenas lê esse campo; a vinculação da tomada à pessoa da sessão, a conciliação de registros legados e o contrato correspondente estão em [operator-conversation-ownership.md](operator-conversation-ownership.md).

## Auditoria

Cada consulta aceita registra um evento estruturado `event=operator_read` com:

- horário (`at`), ação (`queue` ou `history`), identificador interno da pessoa da sessão (`operatorId`) e resultado (`ok`, `not_found`, `not_human` ou `error`);
- referência interna da conversa (`conversationRef`, o `id` da conversa) no histórico e `-` quando não há conversa;
- contagem de itens na fila.

O evento não copia dados pessoais de contato, conteúdo de mensagens, e-mail, senha, token ou cookie. A C03 não altera estado; o mesmo formato de registro com ator, referência interna, horário e resultado serve às mutações das tarefas seguintes, incluindo o envio descrito em [operator-conversation-messaging.md](operator-conversation-messaging.md).

## Validação reproduzível

Testes de integração HTTP com MongoDB de teste em contêiner, sessão individual real e canal simulado por dublê sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
  --tests '*OperatorConversationReadIntegrationTest' \
  --tests '*OperatorReadDisabledIntegrationTest' \
  --tests '*OperatorLegacyIsolationIntegrationTest' \
  --tests '*OperatorIdentityIntegrationTest' \
  --tests '*OperatorPanelControllerTest' \
  --tests '*OperatorPanelServiceTest' \
  --tests '*OperatorPanelConfigurationTest' \
  --tests '*MongoHumanAttendanceGatewayTest' \
  --tests '*OperatorPanelContextIntegrationTest' \
  --offline --no-daemon
```

Resultado desta entrega em 23/12/2026: 37 testes executados, 37 aprovados, 0 falhas.

| Classe | Testes aprovados | Cobertura principal |
|---|---:|---|
| `OperatorConversationReadIntegrationTest` | 5 | Fila e detalhe por HTTP, WAITING/ASSUMED, total aguardando, motivo, contexto, versão, ordem das mensagens, responsável com nome e referência mascarada, registro antigo sem autor, contato fora do modo humano, CEO e atendente, sessão ausente/expirada, token compartilhado recusado, perfil inválido, auditoria sem conteúdo ou segredos, zero chamadas ao canal |
| `OperatorReadDisabledIntegrationTest` | 1 | Identidade desligada não expõe rotas de consulta |
| `OperatorLegacyIsolationIntegrationTest` | 1 | Com identidade ligada, controlador e serviço legados não existem e token compartilhado recebe `401`, enquanto a sessão lê a fila |
| `OperatorIdentityIntegrationTest` | 6 | Regressão da sessão individual da C01 |
| `OperatorPanelControllerTest` | 7 | Regressão do painel legado com token compartilhado |
| `OperatorPanelServiceTest` | 13 | Regressão dos casos de uso legados |
| `OperatorPanelConfigurationTest` | 2 | Regressão da configuração condicional legada |
| `MongoHumanAttendanceGatewayTest` | 1 | Regressão do mapeamento de atendimento |
| `OperatorPanelContextIntegrationTest` | 1 | Regressão do contexto legado com MongoDB de teste |

Os cenários usam apenas identificadores, e-mails e mensagens sintéticas de teste; nenhum dado pessoal ou credencial real é anexado.

## Devolução à Urba

A devolução autenticada da conversa responsável para a Urba está em [operator-conversation-return.md](operator-conversation-return.md).
