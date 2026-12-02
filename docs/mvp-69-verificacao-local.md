# MVP #69 — verificação local

## Pré-requisitos

- JDK 21 (`JAVA_HOME`; neste ambiente, `~/.sdkman/candidates/java/21.0.12-tem`).
- Docker em execução.
- Node.js 24 e dependências instaladas em `apps/poc-chat`.
- Google Chrome disponível para o Playwright.

## Comando único

```bash
./scripts/verify-mvp69.sh          # backend + Vitest + build
./scripts/verify-mvp69.sh --e2e    # inclui Playwright, requer o stack local
```

O script configura `DOCKER_HOST` para o soquete do Docker Desktop e usa `--maxWorkers=2` no Vitest para evitar timeouts por contenção. O Playwright roda com um worker para manter os cenários estáveis.

## Evidência já obtida

| Verificação | Resultado |
| --- | --- |
| Backend com Testcontainers | 809 testes, 0 falhas, 0 erros, 0 ignorados |
| Catálogo das quatro fichas | carrega JSONs e confere a presença de todas as imagens copiadas |
| Vitest | 105 testes, 0 falhas |
| TypeScript + ESLint + build | passaram |
| Playwright (workers=1) | 20 passaram; 2 smoke live ignorados por exigirem stack externo |

## Stack local

Siga [`infra/local-poc/README.md`](../infra/local-poc/README.md). Use apenas `.env.poc` local, contatos fictícios e Asaas sandbox. Os recursos pagos e destrutivos continuam desligados por padrão. Não habilite modelos pagos da Meta nem cobrança real.

### Credencial órfã no Docker pode bloquear o GHCR

Se `docker pull ghcr.io/...` retornar `denied: denied` mesmo para imagens públicas, verifique `~/.docker/config.json`. Uma entrada `ghcr.io` sem credencial válida faz o Docker enviar um header inválido e o registry recusar a requisição. Confirme com:

```bash
docker logout ghcr.io
docker pull ghcr.io/astral-sh/uv:0.11.6-python3.13-trixie
```

O pull anônimo deve funcionar. Não é necessário um token do GitHub para imagens públicas; se o acesso autenticado for realmente necessário, use um PAT com `read:packages` e valide o escopo antes de configurar o Docker.

### O que o stack local cobre

- `./integrations/hermes-agent/scripts/install-local.sh` constrói a imagem base `urbana-hermes-agent:0.20.0` a partir do Hermes fixado em `v2026.8.3`.
- `./integrations/hermes-agent/scripts/run-local.sh -d` constrói a sobreposição PEE-103 e sobe MongoDB, Hermes, Urbana Connect, `poc-chat` e os proxies.
- `http://127.0.0.1:3000` é o simulador de chat; `http://127.0.0.1:8081` é o backend.
- O fluxo conversacional usa o modelo configurado em `HERMES_MODEL` via OpenRouter e pode levar dezenas de segundos por turno.

O formulário de dados fiscais (`/pagamento/dados-fiscais/...`) só é servido com `urbana.payments.asaas.enabled=true`. Com o Asaas desligado, o link e o código são gerados, mas a página responde 403 porque o controller não é registrado. Para completar essa etapa localmente, habilite o Asaas sandbox com uma chave de teste; sem isso, o ensaio termina na escolha da forma de pagamento.

### Asaas sandbox local

Preencha no `.env.poc` (nunca versione esse arquivo):

```bash
ASAAS_ENABLED=true
ASAAS_BASE_URL=https://api-sandbox.asaas.com
ASAAS_API_KEY=<chave sandbox>
ASAAS_WEBHOOK_TOKEN=<token local aleatório>
PAYMENTS_POC_API_ENABLED=true
NOTICES_ENABLED=true
NOTICES_LOCATOR_KEY=<chave AES-256 em base64>
PRIVATE_LINK_CODE_SECRET=<segredo local persistente>
```

O backend precisa alcançar `api-sandbox.asaas.com`. No compose local, a rede `poc_ingress` desabilita masquerade; por isso o serviço `urbana-connect` também entra na rede `llm_egress`, que tem saída. Confirme com:

```bash
docker exec urbana-connect-hermes-poc-urbana-connect-1 \
  sh -c 'timeout 10 bash -c "echo > /dev/tcp/api-sandbox.asaas.com/443" && echo TCP_OK'
```

Para simular a confirmação do Pix sem dinheiro real, envie um evento `PAYMENT_RECEIVED` ao webhook com o token configurado e o `externalReference` da cobrança. O resultado esperado é `{"result":"RELEASED"}` e a conversa passa para `paymentStatus: CONFIRMED`.

Esse evento gerado localmente é útil para diagnóstico, mas não valida o retorno
do provedor. Para o ensaio integrado, use uma cobrança nova e registre que o
briefing está bloqueado enquanto ela estiver pendente. Configure no Asaas
Sandbox um endpoint HTTPS temporário que encaminhe somente o `POST`
`/api/payments/asaas/webhook` ao backend local. Confirme a cobrança pelo
[Sandbox](https://docs.asaas.com/reference/confirmar-pagamento) e verifique a
entrega no provedor e a liberação correspondente na aplicação. Remova o
endpoint de teste ao terminar.

O link do briefing é gravado cifrado em `briefing_locators`. No perfil `poc`,
o contato fictício confirma pelo simulador: envia o código exibido no navegador
na mesma conversa da contratação. O WhatsApp real permanece desligado.

## Recuperação de uma reserva de pagamento ou consentimento

`exclusive_operations` guarda uma reserva por contato (`payment:<contactId>`) ou unidade (`minor-consent:<unitId>`). A reserva é criada antes da ação e removida pelo dono quando a ação termina. `acquiredAt` serve para diagnóstico: a coleção não deve ter índice TTL nem rotina de limpeza por idade. Um processo pausado pode voltar a executar mesmo após um intervalo longo.

`ASAAS_TIMEOUT` (padrão `10s`) limita a conexão e a leitura de cada chamada HTTP do cliente Asaas. Um timeout não prova que o provedor deixou de processar a operação e não autoriza remover a reserva.

Se uma chave ficar presa ou houver `exclusive_operation_release_failed`, trate a recuperação como intervenção operacional:

1. Suspenda novas execuções para a chave e confirme que o processo dono foi encerrado e não pode voltar a executar. Se o dono não puder ser identificado, pare todas as instâncias e workers capazes de executar essas operações no banco até concluir a recuperação. Uma pausa, falta de resposta ou idade da reserva não basta.
2. Reconcilie o estado da operação antes de liberar a chave. Para pagamento, confronte o pedido e as cobranças locais com o Asaas por ID/referência externa, incluindo possíveis efeitos de chamadas sem resposta. Para consentimento, verifique o estado da unidade e a evidência de aceite ou de expurgo. Se o resultado for incerto, preserve a reserva.
3. Após confirmação e autorização operacionais, remova apenas o documento da chave afetada, condicionando a remoção ao `_id` e ao `owner` observados e usando confirmação de escrita por maioria (`w: "majority"`). Confirme a remoção de exatamente um documento antes de retomar o tráfego. Se a reserva mudou, investigue antes de prosseguir.

Na migração da versão que permitia takeover, encerre todas as instâncias antigas que compartilham o banco antes de habilitar as novas; uma instância antiga ainda poderia substituir o dono de uma reserva. Reservas existentes, inclusive as antigas, seguem o mesmo procedimento de recuperação.

Uma tentativa interrompida pode bloquear o pedido mesmo sem reserva. O backend registra a tentativa antes da chamada de criação; `PENDING_CREATION`, `CREATION_FAILED` e cobranças não vigentes com estado ativo exigem reconciliação. A `externalReference` da tentativa é o ID local, independente do método. Ao investigar, confira o Pix ou a sessão de cartão e qualquer pagamento associado. Registre a evidência do provedor no incidente: uma ausência em uma única consulta após timeout não confirma que nada foi criado. Encaminhe pagamento capturado, resultado incerto ou falha de cancelamento para regularização humana e mantenha o pedido bloqueado. Só autorize transição auditada para `SUPERSEDED` quando houver confirmação de que não existe cobrança pagável nem pagamento a conciliar. Preserve o histórico e, se houver, o ID do provedor para associar notificações tardias. Retirar apenas a reserva não libera uma tentativa inconclusiva.

A resposta do provedor é gravada primeiro em `PENDING_CREATION`, com o ID do provedor, sem publicar link nem liberar briefing. Se essa escrita falhar, a compensação só pede cancelamento depois de persistir o bloqueio para revisão; se a gravação do bloqueio falhar, a tentativa continua pendente. Após a confirmação da escrita, a publicação faz uma segunda transição, para `AWAITING_PAYMENT`. Se essa última confirmação se perder, não cancele: uma publicação já gravada pode ser retomada, e uma não gravada continua pendente. Uma captura em revisão fica registrada sem liberar automaticamente o pedido. Isso também vale para registros legados com motivo `PAYMENT_ON_BLOCKED_CHARGE`.

## Limites desta verificação

- O fluxo conversacional multiambiente ainda está em implementação separada.
- O cenário Playwright das fichas oficiais usa o fixture legado; a ficha oficial está coberta por testes Java e pelo catálogo, não por um percurso de navegador completo.
- O ensaio de homologação e o parecer da CEO são etapas separadas.
