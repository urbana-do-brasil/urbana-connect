# Sessão individual e contas do painel

Contrato da autenticação e da administração da equipe no Connect. A funcionalidade fica desligada por padrão. O login público e o cadastro de contas não existem; a primeira CEO é criada por inicialização controlada e as atendentes são criadas pela própria CEO.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga os endpoints de sessão e de contas. Padrão: `false` |
| `OPERATOR_IDENTITY_ORIGIN` | Origem HTTPS exata do painel aceita nas escritas, sem caminho ou consulta |
| `OPERATOR_IDENTITY_BOOTSTRAP_ENABLED` | Cria a CEO na inicialização quando `true`, em conjunto com a chave anterior |
| `OPERATOR_IDENTITY_BOOTSTRAP_EMAIL` | E-mail da CEO inicial; é normalizado e precisa ser único |
| `OPERATOR_IDENTITY_BOOTSTRAP_NAME` | Nome exibido da CEO inicial |
| `OPERATOR_IDENTITY_BOOTSTRAP_PASSWORD_FILE` | Caminho do arquivo montado pelo runtime com a senha inicial; não versionar o conteúdo |

A senha inicial precisa ter entre 12 e 72 bytes. O arquivo deve ser legível apenas pelo processo e é lido apenas quando a inicialização está ligada.

### Inicialização e recuperação restrita

Ligar `OPERATOR_IDENTITY_ENABLED=true` e `OPERATOR_IDENTITY_BOOTSTRAP_ENABLED=true` cria a primeira conta CEO no MongoDB. Repetir a inicialização com o mesmo e-mail não sobrescreve a conta nem a senha; outro e-mail CEO faz a inicialização falhar. O índice único parcial de `role=CEO` também impede uma segunda CEO em concorrência.

Não há rota pública de recuperação. Se a CEO perder o acesso, a recuperação é uma janela administrativa restrita com acesso ao MongoDB e aos segredos do ambiente:

1. Fazer cópia de segurança das coleções `operator_accounts` e `operator_sessions`.
2. Interromper a escrita do painel e revogar as sessões da conta afetada, removendo os documentos de `operator_sessions` ligados ao identificador da conta.
3. Substituir a conta ou o hash de senha somente por procedimento técnico autorizado, com nova senha de pelo menos 12 bytes, e registrar responsável, horário e motivo.
4. Remover o arquivo de senha da inicialização e reabrir o painel, validando o novo login e a saída.

Nunca colocar senha, token ou cookie em issue, log ou documento.

## Endpoints de sessão

Todos ficam sob `/api/operator/session`, respondem com `Cache-Control: no-store` e usam JSON quando há corpo.

| Operação | Caminho | Composição | Respostas |
|---|---|---|---|
| Login | `POST /api/operator/session` | `{"email":"...","password":"..."}` com cabeçalho `Origin` igual à origem do painel | `200` com pessoa e cookie de sessão; `401` com erro genérico; `403` para origem estrangeira; `429` após cinco falhas na janela de 15 minutos |
| Sessão atual | `GET /api/operator/session` | Cookie de sessão | `200` com pessoa; `401` sem sessão válida |
| Atividade | `POST /api/operator/session/activity` | Cookie e `Origin` permitido | `204` e renovação da inatividade limitada ao prazo absoluto; `401` ou `403` |
| Saída | `DELETE /api/operator/session` | Cookie e `Origin` permitido | `204`, sessão revogada e cookie apagado; `403` para origem estrangeira |
| Primeiro acesso | `POST /api/operator/session/first-access` | `{"email":"...","code":"...","password":"..."}` com `Origin` permitido; sem sessão | `204` com senha definitiva gravada e código consumido; `400` para dados ou senha inválidos; `401 invalid_access_code` genérico; `403` para origem estrangeira; `429` após cinco falhas na janela de 15 minutos |
| Troca de senha | `POST /api/operator/session/password` | `{"currentPassword":"...","newPassword":"..."}` com cookie de sessão e `Origin` permitido | `204`, senha alterada, cookie apagado e todas as sessões revogadas; `400` para dados, senha nova ou senha atual inválidos; `401` sem sessão; `403` para origem estrangeira |

A resposta de login e de sessão contém somente `id`, `name`, `email` e `role`. O hash de senha, o token da sessão e o token de sessão armazenado nunca são devolvidos. Respostas de credenciais inválidas usam o mesmo corpo e status para e-mail inexistente, senha incorreta, conta desativada ou conta ainda sem senha definitiva.

A senha definitiva tem entre 12 e 72 bytes. O primeiro acesso e a troca de senha não criam sessão automaticamente: depois de definir a senha, a pessoa faz login normalmente.

### Cookie

O cookie tem o nome `__Host-urbana-operator`, sem `Domain`, com `Path=/`, `Secure`, `HttpOnly` e `SameSite=Strict`. O valor é opaco, aleatório, com 256 bits, e apenas o resumo SHA-256 é persistido em `operator_sessions`. O navegador deve estar em HTTPS.

O prazo de inatividade é 30 minutos e o prazo absoluto é 12 horas. Consultar a sessão ou atualizar a fila não renova a inatividade. A ação explícita de atividade renova até o limite absoluto. O logout revoga a sessão no banco mesmo antes de o cookie expirar no navegador.

### Proteção contra requisições forjadas

Escritas exigem o cabeçalho `Origin` exatamente igual a `OPERATOR_IDENTITY_ORIGIN`; requisições sem `Origin` ou com outra origem retornam `403 origin_not_allowed`. A combinação de `SameSite=Strict`, cookie `__Host-` e validação de origem complementa a proteção. O navegador nunca envia um identificador de pessoa como autoridade: a identidade vem da sessão resolvida pelo Connect.

## Contas e equipe

A administração fica sob `/api/operator/accounts`. Todas as rotas exigem sessão válida de uma conta com papel `CEO`; o ator é sempre derivado da sessão, nunca do corpo. Escritas exigem também o cabeçalho `Origin` permitido. Um atendente autenticado recebe `403 forbidden` e tentativas de elevação para `CEO` são recusadas com `400 invalid_role`.

Os corpos aceitam somente os campos documentados; campo desconhecido ou formato inválido retorna `400 invalid_request`.

| Operação | Caminho | Composição | Respostas |
|---|---|---|---|
| Criar atendente | `POST /api/operator/accounts` | Sessão de CEO + `Origin`; `{"name":"...","email":"...","role":"ATTENDANT"}`; `role` pode ser omitido e nunca pode ser `CEO` | `201` com `id`, `name`, `email`, `role`, `active` e `accessCode` exibido apenas nesta resposta; `400` dados inválidos ou papel inválido; `401` sem sessão; `403` origem ou perfil; `409 email_in_use` |
| Listar contas | `GET /api/operator/accounts` | Sessão de CEO | `200` com lista ordenada por e-mail contendo apenas `id`, `name`, `email`, `role` e `active`, incluindo a CEO; sem código; `401` ou `403` |
| Consultar conta | `GET /api/operator/accounts/{id}` | Sessão de CEO | `200` com os mesmos campos sem código; `401`, `403` ou `404 account_not_found` |
| Redefinir acesso | `POST /api/operator/accounts/{id}/access-reset` | Sessão de CEO + `Origin`; sem corpo | `200` com a conta e novo `accessCode` exibido uma vez; invalida o código anterior, remove a senha definitiva e revoga todas as sessões da conta; `401`, `403`, `404`, `409 account_inactive` ou `409 ceo_protected` |
| Desativar atendente | `POST /api/operator/accounts/{id}/deactivate` | Sessão de CEO + `Origin`; sem corpo | `200` com `active=false`; revoga todas as sessões, invalida código pendente e libera cada conversa sob responsabilidade da conta uma única vez para `WAITING` preservando histórico/modo humano/Urba pausada; `401`, `403`, `404`, `409 account_already_inactive` (após retomar liberação pendente), `409 ceo_protected` ou `500 release_failed`; detalhes em [operator-conversation-release.md](operator-conversation-release.md) |
| Reativar atendente | `POST /api/operator/accounts/{id}/reactivate` | Sessão de CEO + `Origin`; sem corpo | `200` com `active=true`; conclui liberação pendente, não cria sessão nem reemite código, exige novo login; `401`, `403`, `404`, `409 account_already_active` ou `409 ceo_protected` |

O e-mail é aparado e normalizado para minúsculas antes de ser gravado. Duas criações simultâneas do mesmo e-mail, mesmo com caixas diferentes, resultam em uma única conta: uma recebe `201` e a outra `409 email_in_use`, garantido pelo índice único do MongoDB.

O código de primeiro acesso ou redefinição é opaco, aleatório, válido por 30 minutos e de uso único. O valor bruto só aparece na resposta da criação ou da redefinição; apenas o resumo SHA-256 e o vencimento ficam no banco. Cada nova emissão substitui o código anterior e exige nova senha antes de liberar dados. Código vencido, reutilizado, substituído ou incorreto retorna o mesmo `401 invalid_access_code`, sem distinguir se o e-mail existe. O consumo do código e a gravação da senha são atômicos; duas chamadas simultâneas com o mesmo código produzem um único sucesso.

A conta recém-criada fica ativa, mas sem senha definitiva e não consegue fazer login nem obter sessão. Ao desativar uma conta, o código pendente é invalidado. Ao reativar, a pessoa precisa fazer login novamente; uma conta que nunca definiu senha precisa de nova redefinição de acesso.

### Proteção da CEO

A CEO não pode ser desativada, reativada ou ter o acesso redefinido por estas rotas; essas tentativas retornam `409 ceo_protected`. A CEO pode atender e trocar a própria senha com a senha atual. A recuperação da CEO permanece no procedimento administrativo restrito descrito acima. Não existe rota para alterar papel de conta nem para criar uma segunda CEO.

### Erros

Todos os erros usam corpo JSON `{"error":"codigo"}` sem detalhes sensíveis:

| Status | Códigos |
|---|---|
| `400` | `invalid_request`, `invalid_role`, `invalid_password`, `invalid_current_password` |
| `401` | `session_required`, `invalid_credentials`, `invalid_access_code` |
| `403` | `origin_not_allowed`, `forbidden` |
| `404` | `account_not_found` |
| `409` | `email_in_use`, `ceo_protected`, `account_inactive`, `account_already_inactive`, `account_already_active` |
| `429` | `try_again_later` com `Retry-After: 900` |

## Persistência e auditoria

Coleções no MongoDB do Connect:

- `operator_accounts`: identificador, nome, e-mail normalizado em minúsculas e sem espaços, papel (`CEO` ou `ATTENDANT`), estado ativo, hash bcrypt da senha, resumo SHA-256 do código pendente e vencimento do código. O e-mail é único e existe no máximo uma conta com papel `CEO`. O hash de senha fica ausente enquanto a conta aguarda o primeiro acesso ou após uma redefinição.
- `operator_sessions`: resumo do token, identificador da conta, expiração por inatividade e expiração absoluta. Índices TTL removem documentos vencidos. Troca de senha, redefinição e desativação removem todas as sessões da conta afetada.
- `operator_login_limits`: contador por janela de 15 minutos, com chaves separadas para login e primeiro acesso, também com limpeza automática.

Eventos auditados em log estruturado com `event=operator_identity`, data/hora (`at`), ação, identificador interno do ator (`actorId`), identificador interno da conta afetada (`subjectId`) e resultado: `bootstrap`, `login`, `logout`, `account_create`, `access_reset`, `first_access`, `password_change`, `account_deactivate`, `account_reactivate` e tentativas administrativas negadas. A liberação das conversas na desativação e a liberação individual emitem eventos próprios `event=operator_conversation_release` descritos em [operator-conversation-release.md](operator-conversation-release.md). Senha, código de acesso, token, cookie, e-mail e conteúdo de conversa nunca são copiados para o log.

## Validação reproduzível

Testes automatizados com MongoDB de teste em contêiner e canal simulado, sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test \
    --tests '*OperatorIdentityIntegrationTest' \
    --tests '*OperatorPanelControllerTest' \
    --tests '*OperatorAccountsIntegrationTest' \
    --offline --no-daemon
```

Resultado desta entrega em 23/12/2026: `OperatorAccountsIntegrationTest` com 12 testes, `OperatorIdentityIntegrationTest` com 6 testes e `OperatorPanelControllerTest` com 7 testes, todos aprovados (25 testes). O contexto HTTP usa `MongoDBContainer` com `mongo:6.0.5` e substitui `WhatsAppMessageGateway` por um mock, conferindo zero interações; nenhum envio externo é feito.

Cenários cobertos na nova suíte: criação com e-mail normalizado e código exibido uma vez; senha definitiva obrigatória antes do login; código incorreto, vencido, reutilizado e substituído; limite de tentativas do primeiro acesso; primeiro acesso concorrente com um único sucesso; criação concorrente do mesmo e-mail em caixas diferentes com uma única conta; troca e redefinição revogando todas as sessões; desativação invalidando sessões e reativação exigindo novo login; atendente bloqueado em todas as rotas administrativas; elevação a CEO recusada; CEO protegida; origem, campos desconhecidos e status `400`, `401`, `403`, `404`, `409` e `429`; auditoria com ator, referência interna, horário e resultado sem senha ou código.

## Consulta e envio autenticados

As rotas de fila e histórico autenticadas pela sessão individual, o tratamento de responsável e registros antigos e a validação correspondente estão em [operator-conversation-read.md](operator-conversation-read.md). A tomada de posse está em [operator-conversation-ownership.md](operator-conversation-ownership.md), o envio idempotente de respostas está em [operator-conversation-messaging.md](operator-conversation-messaging.md), a liberação de conversas está em [operator-conversation-release.md](operator-conversation-release.md) e a devolução à Urba, com confirmação de posse, idempotência e auditoria, está em [operator-conversation-return.md](operator-conversation-return.md).
