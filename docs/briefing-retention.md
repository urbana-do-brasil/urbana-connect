# Expurgo e retenção do briefing (T10 / #79)

**Estado:** implementação local e testes automatizados isolados. Não há ativação
de scheduler, operação destrutiva em ambiente, acesso a backup de produção ou
migração de dados reais nesta entrega.

## Regra de negócio

- A arquiteta autenticada e atribuída à unidade registra a **data efetiva da
  entrega** em `POST /api/briefing/architect/{briefingId}/delivery`.
- O suporte termina exatamente **três meses de calendário** depois da data
  registrada. Exemplo: entrega em `2027-01-31` termina em `2027-04-30`.
- Depois do fim do suporte, respostas, medidas, observações, fotos, vídeo e os
  objetos privados daquela unidade podem ser expurgados.
- Cancelamento definitivo **sem entrega**, decidido por pessoa autorizada,
  também permite o expurgo. Pedido **em análise** nunca dispara expurgo.
- Uma preservação justificada (hold) bloqueia o expurgo até liberação explícita.
  O sistema não libera hold automaticamente nem o substitui por prazo.
- Termos aceitos, evidências contratuais e histórico de pagamentos têm guarda
  separada e nunca são apagados por este fluxo.

## Tombstone e falha fechada

Antes de qualquer remoção física, o sistema grava um tombstone durável em
`briefing_retention_dispositions`:

| Estado | Significado |
| --- | --- |
| `ACTIVE` | Ainda pode estar dentro do suporte, em hold, em análise ou já elegível. |
| `DISPOSING` | Expurgo iniciado e incompleto. Todo acesso ao briefing falha fechado; a operação é retentável. |
| `DISPOSED` | Expurgo concluído. O tombstone permanece para impedir ressurreição por link antigo, cookie antigo ou restauração de documentos. |

Enquanto o tombstone estiver em `DISPOSING` ou `DISPOSED`:

- o link original e um link encaminhado não devolvem conteúdo;
- um cookie de navegador antigo não lê nem grava;
- o painel da arquiteta não lê, lista, revisa ou baixa arquivos;
- uma tentativa de criar um novo rascunho é recusada e o registro criado por
  corrida é removido pelo identificador exato;
- o reenvio reativo do localizador também consulta o tombstone da unidade antes
  e depois da gravação. Em `DISPOSING`/`DISPOSED` não há rotação de hash nem
  recriação do localizador cifrado; se o expurgo começar durante o reenvio, o
  hash anterior é restaurado e a cópia cifrada daquela unidade é apagada;
- uma restauração de documentos antigos continua inacessível e pode ser
  expurgada novamente pela mesma operação isolada.

A checagem pós-gravação é uma reconciliação local, não uma transação
distribuída entre o tombstone, a cobrança e o cofre de localizadores. Se uma
falha de armazenamento impedir tanto a restauração do hash quanto a remoção da
cópia cifrada, o tombstone ainda bloqueia todo acesso ao conteúdo; a cópia
residual não autoriza leitura e deve ser tratada pela operação de expurgo.

## Superfície operacional

Toda a superfície abaixo é **default-off** e exige
`urbana.briefing.retention.operations-enabled=true` mais um bearer token
próprio em `urbana.briefing.retention.operations-token`. Esse token não é a
credencial da arquiteta, o token do painel de atendimento nem o link do cliente.

| Método | Caminho | Uso |
| --- | --- | --- |
| `GET` | `/api/briefing/retention/operations` | Lista critérios, prazo, hold, cancelamento e elegibilidade por unidade. |
| `POST` | `/api/briefing/retention/operations/{briefingId}/cancellation-requests` | Registra pedido em análise, sem expurgo. |
| `POST` | `/api/briefing/retention/operations/{briefingId}/cancellation-decisions` | Decide `DEFINITIVE` ou `REJECTED`; o definitivo sem entrega pode expurgar. |
| `POST` | `/api/briefing/retention/operations/{briefingId}/holds` | Registra preservação justificada com motivo e responsável. |
| `POST` | `/api/briefing/retention/operations/{briefingId}/holds/release` | Libera a preservação de forma explícita. |
| `POST` | `/api/briefing/retention/operations/{briefingId}/purge` | Aprova e executa uma operação isolada; exige `approved: true` e motivo. |

A listagem devolve `policy` com os critérios finais aplicados (três meses de
calendário, hold ativo bloqueia, cancelamento em análise bloqueia, guarda
contratual/financeira preservada e scheduler automático desligado) e, por
unidade, `eligibleNow`, `blockingReasons` e `retryable`.

O expurgo só remove:

1. o documento exato de `briefing_drafts` daquela unidade;
2. as linhas exatas de `briefing_attachments` daquele briefing;
3. as chaves de objeto privadas atribuídas a essas linhas, incluindo chaves
   substituídas registradas atomicamente na troca de anexo do T06 quando a
   remoção best-effort anterior falhou.

Não há `deleteMany` por status, por intervalo, por cobrança conjunta ou por
prefixo. Cada operação é limitada ao `briefingId`/unidade do tombstone.

## Scheduler

`urbana.briefing.retention.scheduler-enabled` é `false` por padrão. Mesmo
quando habilitado, o scheduler apenas:

- retenta tombstones `DISPOSING`;
- inicia expurgos `ACTIVE` cujo prazo já terminou ou cujo cancelamento
  definitivo foi autorizado.

Ele não libera hold, não decide cancelamento, não apaga termos/pagamentos e não
faz varredura ampla. Ativar o scheduler é uma decisão operacional separada e
não faz parte desta entrega.

## Backups e restauração — política obrigatória antes de produção

**Não há backup de produção configurado ou testado neste repositório.** Os
testes deste ticket usam Mongo isolado, arquivos temporários e uma restauração
sintética de documentos antigos; isso **não** comprova backup real, retenção de
backup, point-in-time recovery ou restore de objeto privado.

Antes de ativar expurgo em produção, a operação deve:

1. identificar todos os armazenamentos que contêm briefing: MongoDB, volume de
   objetos privados e snapshots/backups de ambos;
2. definir por escrito a janela e a retenção dos backups, incluindo se um
   restore pode trazer de volta documentos anteriores ao tombstone;
3. executar um ensaio de restauração em ambiente isolado com dados fictícios,
   sem montar backup real no ambiente de aplicação;
4. restaurar primeiro o tombstone mais recente ou reaplicar a trilha de
   disposições antes de liberar tráfego de leitura;
5. para cada tombstone `DISPOSED`, reexecutar a operação isolada de expurgo e
   comprovar que o link, o cookie antigo, o painel e os objetos privados não
   devolvem conteúdo;
6. manter o ambiente sem tráfego de clientes até a reconciliação terminar;
7. registrar evidência do ensaio e aprovar formalmente o procedimento.

Se um restore antigo trouxer apenas `briefing_drafts`/`briefing_attachments`
sem o tombstone, a aplicação não tem como distinguir esse conteúdo de um
briefing ainda ativo. Por isso a restauração deve incluir a coleção de
disposições ou reaplicar os tombstones antes de qualquer leitura. Esse risco é
operacional e permanece em aberto até o ensaio acima.

## Gates ainda abertos

- Credencial de produção da arquiteta e da operação de retenção (SSO/gestão de
  segredo) continua pendente; as implementações locais são demonstrativas.
- Ativação do scheduler e execução em homologação exigem aprovação operacional
  separada.
- Ensaio de restore/backup real não foi executado.
- A troca de anexos cobre órfãos atribuíveis por metadado; objetos sem qualquer
  registro de briefing não são varridos por design, para evitar exclusão ampla.
