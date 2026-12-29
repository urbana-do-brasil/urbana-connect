# Link de agendamento após aprovação — T08

Implementação do ticket [#77](https://github.com/urbana-do-brasil/urbana-connect/issues/77)
sob a especificação [#69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).
O recorte começa no fim do T05: a arquiteta aprovou os materiais de uma
unidade. O T08 cria uma entrega durável e específica da unidade com o link
autoritativo da agenda e o contexto necessário para a arquiteta. O T08 **não**
reserva horário, não consulta o Google e não confirma presença.

## Escopo entregue

- Uma unidade aprovada gera um handoff próprio, com `briefingId`, revisão,
  cobrança, unidade de contratação, serviço, ambiente e o link de agendamento
  configurado.
- A fila de agendamento é consultável pela arquiteta responsável em uma API
  autenticada, sem identidade do cliente, respostas, medidas ou anexos.
- Uma unidade pendente não bloqueia a unidade aprovada: cada unidade tem seu
  próprio handoff e seu próprio estado.
- A reconciliação periódica transforma cada revisão aprovada em um handoff
  durável e reavalia a fila. A entrega automática é suprimida quando a conversa
  está em atendimento humano, quando o saldo de inferência está esgotado,
  quando a janela de atendimento do WhatsApp expirou ou quando a unidade
  deixou de estar aprovada na mesma revisão.
- O handoff distingue claramente:
  - `QUEUED`: o link existe apenas dentro do Urbana Connect; nada foi enviado;
  - `SENT`: o transporte aceitou a mensagem; isso não é reserva;
  - `HANDOFF_READY`: o contexto da unidade fica disponível para a arquiteta
    somente depois do aceite do transporte.
- O transporte de saída é um seam testável. A produção usa um adaptador
  desabilitado; os testes usam um transporte falso que registra o que recebeu.
  Nenhum modelo pago da Meta e nenhum provedor real são chamados neste ticket.
- O link configurado é validado na inicialização quando a feature está ligada:
  precisa ser HTTPS, de um host autoritativo do Google Agenda e apontar para
  uma página concreta. Nenhuma agenda de produção é inventada.

## Fluxo

1. A arquiteta aprova a unidade pelo painel (`POST
   /api/briefing/architect/{briefingId}/review` com `APPROVED`).
2. O reconciliador lê apenas as revisões aprovadas e materializa um
   `unit_scheduling_handoffs` idempotente, chaveado por
   `briefingId + revisão`. O intervalo padrão é 15s, com atraso inicial de 5s.
3. Se a tentativa automática estiver ligada, o serviço avalia os gates na
   ordem: unidade ainda aprovada, conversa existente, pausa humana, saldo de
   inferência, janela de atendimento e endereço do canal.
4. Se algum gate bloquear, o handoff permanece `QUEUED`, com
   `deliveryBlockedReason` e `sentAt` vazio. Nada é apresentado como enviado.
   O reconciliador reavalia a fila no próximo ciclo.
5. Se todos os gates permitirem, o outbox do T09 faz a claim durável e o
   transporte falso/real recebe a mensagem. O aceite grava `SENT` no aviso e o
   contexto vira `HANDOFF_READY` em uma única transição atômica
   (`sentAt` + `handoffReadyAt`); um aviso já `SENT` é recuperado sem reenvio.
6. A arquiteta consulta a fila e o handoff pela API. O horário e a confirmação
   continuam sendo do Google Agenda.

## API

Rotas sob a identidade própria da arquiteta, sem cookie do cliente e sem token
do painel de atendimento humano:

| Método | Path | Efeito |
| --- | --- | --- |
| `GET` | `/api/briefing/architect/scheduling/queue` | Fila de handoffs da arquiteta autenticada |
| `GET` | `/api/briefing/architect/scheduling/{handoffId}` | Um handoff, somente se atribuído à arquiteta |

A resposta contém apenas `id`, `briefingId`, `briefingRevision`, `chargeId`,
`contractingUnitId`, `serviceType`, `serviceName`, `environmentName`,
`bookingUrl`, `deliveryStatus`, tempos de fila/envio/handoff, motivo de bloqueio
e contagem de tentativas. Telefone, contato e conteúdo do briefing não fazem
parte da resposta.

Quando o recurso está habilitado, uma pergunta explícita sobre link, entrega ou
status da agenda no chat usa essa mesma leitura durável, filtrada pelo contato,
pela conversa, pelo pedido atual e pela unidade citada. O link só é recuperado
para unidade com envio aceito pelo canal; unidade pendente ou bloqueada recebe
o estado real e recuperação segura, sem confirmar entrega e sem expor o link de
outra unidade ou de compra anterior. Nomes compostos de ambiente exigem o nome
completo e nome curto não responde por ambiente composto; menção parcial ou
ambígua não devolve link, e cortesia no fim do pedido preserva o nome exato.
Ambientes numerados distinguem “Sala 1”, “Sala 2” e “Sala 10” sem casamento por
prefixo. Sem pedido no gateway, a
unidade atual da conversa limita a leitura e o fallback legado só vale sem esse
identificador. A mesma seleção pela revisão mais recente do handoff alimenta a
resposta ao canal e a exibição no simulador. Perguntas gerais de prazo ou
horário de atendimento continuam com o Hermes, e o modo humano permanece em
silêncio ([detalhes em `notices-whatsapp-t09.md`](notices-whatsapp-t09.md)).

## Configuração

| Variável | Padrão | Uso |
| --- | --- | --- |
| `SCHEDULING_ENABLED` | `false` | Liga o recorte de agendamento |
| `SCHEDULING_BOOKING_URL` | vazio | Link autoritativo; obrigatório quando ligado |
| `SCHEDULING_DISPATCH_ENABLED` | `false` | Liga a tentativa automática pelo seam de entrega |
| `SCHEDULING_SCHEDULER_ENABLED` | `true` | Liga a reconciliação periódica das aprovações |
| `SCHEDULING_RECONCILE_INTERVAL` | `15s` | Intervalo entre reconciliações |
| `SCHEDULING_INITIAL_DELAY` | `5s` | Atraso inicial da reconciliação |

A janela de atendimento de 24h é uma única política do outbox de avisos
(`urbana.notices.customer-service-window` / `NOTICES_CUSTOMER_SERVICE_WINDOW`).
O T08 não mantém uma segunda definição: os gates de silêncio, saldo e janela são
aplicados pelo T09 antes de qualquer envio.

O `booking-url` aceita apenas hosts `calendar.google.com` e
`calendar.app.google`, com caminho de página. O link é gravado no handoff
quando a revisão aprovada é materializada, então uma mudança posterior de
configuração não altera um handoff já enfileirado.

Com `SCHEDULING_DISPATCH_ENABLED=false`, o handoff fica `QUEUED` e a fila já
pode ser usada para a arquiteta. Com `true` e sem um `SchedulingLinkSender`
autorizado, o adaptador padrão rejeita a entrega e o handoff continua
`QUEUED`. O T09 (#78) é quem liga o envio real de WhatsApp, a autorização e os
modelos pagos.

## Evidências automatizadas

- `SchedulingHandoffIntegrationTest`: integração pela API com MongoDB isolado
  em Testcontainers, identidade sintética e transporte falso. Cobre:
  - aprovação de uma unidade com a outra ainda pendente, sem bloqueio global;
  - link e contexto específicos da unidade, sem vazamento de outra unidade;
  - `QUEUED` sem `sentAt` e sem chamada ao transporte em pausa humana;
  - supressão por saldo esgotado;
  - supressão fora da janela de 24h aplicada pelo outbox do T09 e retomada após novo inbound;
  - retomada após o fim da pausa, sem criar segundo handoff;
  - reconciliação repetida e reaprovação sem segundo handoff nem segundo envio;
  - fila e handoff inacessíveis para outra arquiteta e para requisição anônima.
- `SchedulingPropertiesTest`: validação do link autoritativo.
- `UnitSchedulingHandoffTest`: estados `QUEUED -> SENT -> HANDOFF_READY` e
  bloqueio sem envio.
- `DefaultSchedulingMessageRendererTest`: a mensagem contém apenas unidade e
  link, sem telefone, identificadores internos ou outro ambiente.
- `ArchitectReviewApp.test.tsx`: a seção somente leitura de Agendamentos lista a
  unidade, o estado e o link autoritativo, sem criar ou confirmar reserva.

## Interface da arquiteta e status do contexto

O contexto da unidade aprovada está disponível na API autenticada da arquiteta:
fila e handoff trazem serviço, ambiente, revisão, cobrança, unidade, link de
agendamento, estado de entrega e motivo de bloqueio, sem telefone, respostas,
medidas ou anexos. A autenticação usa a identidade da arquiteta, não o token do
painel de atendimento humano.

O `poc-chat` entrega o painel de revisão (`/painel/revisao`) e uma seção
somente leitura de **Agendamentos** no mesmo painel. Ela lista a fila da
arquiteta autenticada, mostra o estado da entrega, o motivo de bloqueio e o link
autoritativo da agenda para a unidade correta. A tela **não** cria, altera ou
confirma reserva; abrir o link apenas conduz à agenda, cuja confirmação continua
sendo do Google.

A usabilidade visual está coberta por teste de componente com API falsa. A
evidência de aceite continua sendo a reserva efetiva na agenda de teste
autorizada, não a renderização da fila.

## Gate manual de reserva

A evidência de aceite do ticket é a reserva efetiva na agenda de teste
autorizada, não o envio do link. O teste automatizado **não** afirma que o
cliente clicou, reservou ou recebeu confirmação. O roteiro manual, quando a
agenda autorizada estiver disponível, é:

1. Configurar `SCHEDULING_BOOKING_URL` com a agenda de teste autorizada.
2. Aprovar uma unidade fictícia e confirmar o handoff `HANDOFF_READY`.
3. Abrir o link no navegador, escolher um horário fictício e concluir a reserva.
4. Conferir a reserva na conta autorizada do Google Agenda e registrar a
   evidência no ticket.
5. Confirmar que o Urbana Connect não criou horário, não sincronizou a agenda e
   não duplicou a confirmação.

Sem agenda autorizada, o gate permanece aberto; o teste local com transporte
falso demonstra somente o enfileiramento e as regras de supressão.

## Fora do escopo e pendências

- Sincronização, recadastro, callbacks do Google, criação de evento e
  confirmação duplicada: fora do T08.
- Envio real de WhatsApp, autorização de avisos e modelos pagos: T09 (#78).
- Correção/reenvio do briefing e nova aprovação: T06 (#75). O T08 revalida a
  revisão aprovada antes de qualquer envio e não altera o estado de revisão.
- A reconciliação é eventual: a unidade aparece na fila no próximo ciclo do
  scheduler (ou quando o operador chama a reconciliação). Handoffs antigos de
  revisões substituídas permanecem no histórico e não são enviados, pois o
  gate revalida a revisão aprovada.
- O envio real passou a ser responsabilidade do T09
  ([`notices-whatsapp-t09.md`](notices-whatsapp-t09.md)). A claim durável do
  outbox precede o transporte, a transição `QUEUED -> HANDOFF_READY` é atômica
  e um aviso já aceito é recuperado sem reenvio. Sem o outbox, o handoff fica
  `QUEUED` com `NOTICE_OUTBOX_DISABLED`; não existe envio direto sem claim.
- Identidade de produção da arquiteta e agenda autorizada continuam pendentes
  de provisionamento operacional.
