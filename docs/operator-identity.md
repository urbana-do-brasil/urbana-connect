# Sessão individual do painel

Contrato da autenticação da equipe no Connect. A funcionalidade fica desligada por padrão. O login público e o cadastro de contas não existem; a primeira CEO é criada por inicialização controlada.

## Configuração

| Variável | Uso |
|---|---|
| `OPERATOR_IDENTITY_ENABLED` | Liga os endpoints de sessão. Padrão: `false` |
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

## Endpoints

Todos ficam sob `/api/operator/session`, respondem com `Cache-Control: no-store` e usam JSON quando há corpo.

| Operação | Caminho | Composição | Respostas |
|---|---|---|---|
| Login | `POST /api/operator/session` | `{"email":"...","password":"..."}` com cabeçalho `Origin` igual à origem do painel | `200` com pessoa e cookie de sessão; `401` com erro genérico; `403` para origem estrangeira; `429` após cinco falhas na janela de 15 minutos |
| Sessão atual | `GET /api/operator/session` | Cookie de sessão | `200` com pessoa; `401` sem sessão válida |
| Atividade | `POST /api/operator/session/activity` | Cookie e `Origin` permitido | `204` e renovação da inatividade limitada ao prazo absoluto; `401` ou `403` |
| Saída | `DELETE /api/operator/session` | Cookie e `Origin` permitido | `204`, sessão revogada e cookie apagado; `403` para origem estrangeira |

A resposta de login e de sessão contém somente `id`, `name`, `email` e `role`. O hash de senha, o token da sessão e o token de sessão armazenado nunca são devolvidos. Respostas de credenciais inválidas usam o mesmo corpo e status para e-mail inexistente, senha incorreta ou conta desativada.

### Cookie

O cookie tem o nome `__Host-urbana-operator`, sem `Domain`, com `Path=/`, `Secure`, `HttpOnly` e `SameSite=Strict`. O valor é opaco, aleatório, com 256 bits, e apenas o resumo SHA-256 é persistido em `operator_sessions`. O navegador deve estar em HTTPS.

O prazo de inatividade é 30 minutos e o prazo absoluto é 12 horas. Consultar a sessão ou atualizar a fila não renova a inatividade. A ação explícita de atividade renova até o limite absoluto. O logout revoga a sessão no banco mesmo antes de o cookie expirar no navegador.

### Proteção contra requisições forjadas

Escritas exigem o cabeçalho `Origin` exatamente igual a `OPERATOR_IDENTITY_ORIGIN`; requisições sem `Origin` ou com outra origem retornam `403`. A combinação de `SameSite=Strict`, cookie `__Host-` e validação de origem complementa a proteção. O navegador nunca envia um identificador de pessoa como autoridade: a identidade vem da sessão resolvida pelo Connect.

## Persistência e auditoria

Coleções no MongoDB do Connect:

- `operator_accounts`: identificador, nome, e-mail normalizado em minúsculas e sem espaços, papel, estado ativo e hash bcrypt da senha. O e-mail é único e existe no máximo uma conta com papel `CEO`.
- `operator_sessions`: resumo do token, identificador da conta, expiração por inatividade e expiração absoluta. Índices TTL removem documentos vencidos.
- `operator_login_limits`: contador por janela de 15 minutos e e-mail normalizado, também com limpeza automática.

Os eventos `bootstrap`, `login`, `logout` e `limited` são registrados em log estruturado com data/hora, ação, identificador interno da conta (quando existe) e resultado. Senha, token, cookie e conteúdo de conversa nunca são copiados para o log.

## Validação reproduzível

Testes automatizados com MongoDB de teste em contêiner e canal simulado, sem envio externo:

```sh
cd apps/urbana-connect-api
docker run --rm --network=host \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v "$PWD:$PWD" -v /var/lib/openbot/.gradle:/root/.gradle -w "$PWD" \
  -e TESTCONTAINERS_RYUK_DISABLED=true \
  eclipse-temurin:21-jdk-jammy \
  ./gradlew test --tests '*OperatorIdentityIntegrationTest' --tests '*OperatorPanelControllerTest' --offline --no-daemon
```

Resultado desta entrega em 23/12/2026: `OperatorIdentityIntegrationTest` com 6 testes e `OperatorPanelControllerTest` com 7 testes, todos aprovados. Os cenários cobertos incluem login normalizado, cookie `__Host-` com `Secure`, `HttpOnly`, `SameSite=Strict` e sem `Domain`, sessão e saída, origem estrangeira, conta desativada sem revelar existência, limite de tentativas, inatividade sem renovação por consulta, renovação limitada a 12 horas e inicialização repetida sem sobrescrever ou criar segunda CEO.

## Consulta autenticada

As rotas de fila e histórico autenticadas pela sessão individual, o tratamento de responsável e registros antigos e a validação correspondente estão em [operator-conversation-read.md](operator-conversation-read.md).
