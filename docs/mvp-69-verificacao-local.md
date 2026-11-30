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
