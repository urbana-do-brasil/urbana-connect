# Envio e revisão do briefing — T05

Implementação do ticket [#74](https://github.com/urbana-do-brasil/urbana-connect/issues/74)
sob a especificação [#69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).
Este recorte começa no fim do T04: o cliente já preencheu e retomou o rascunho;
agora ele envia deliberadamente o material, a unidade entra em **Aguardando
revisão** e a arquiteta responsável aprova ou registra o que falta.

> Evolução: o [#75](https://github.com/urbana-do-brasil/urbana-connect/issues/75)
> adiciona a correção apenas dos itens pedidos, o reenvio para uma nova revisão
> e o aviso simulado de orientação ao cliente. Consulte
> [`briefing-correcoes-t06.md`](briefing-correcoes-t06.md). O T05 permanece como
> registro do envio e da primeira decisão humana.

## Escopo entregue

- Envio explícito do cliente autenticado pelo mesmo link e pela sessão de
  navegador confirmada no WhatsApp da contratação.
- Bloqueio do envio quando faltam as medidas obrigatórias ou a quantidade
  mínima de fotos do serviço habilitado. O vídeo continua opcional no envio
  inicial.
- Unidade persistida em **Aguardando revisão**, consultável pela arquiteta
  atribuída em uma fila própria.
- Um aviso interno por envio, por SMTP, com link privado do painel e sem dados
  do cliente, respostas, medidas ou anexos.
- Aprovação humana ou registro de itens pendentes por unidade.
- Rascunho, respostas, medidas e anexos bloqueados para edição enquanto a
  unidade está em revisão ou já foi revisada.
- Nenhuma correção/reenvio, nenhum agendamento e nenhum envio de WhatsApp ou
  modelo pago. Esses passos pertencem ao T06 (#75) e ao T08 (#77).

## Fluxo

1. O cliente confirma o acesso pelo WhatsApp da contratação (T04).
2. Preenche medidas, respostas e ao menos uma foto. O vídeo é opcional.
3. Toca em **Enviar para revisão**. A API valida os requisitos do serviço.
4. Em caso de falta de material, a resposta é `409 BRIEFING_INCOMPLETE` com a
   lista de itens (`MEASUREMENTS`, `PHOTOS`, `VIDEO` quando exigido).
5. Com o material mínimo, a transição `DRAFT -> AWAITING_REVIEW` é atômica. Só
   o vencedor cria a entrada durável na fila e dispara o aviso interno.
6. A arquiteta autenticada vê a unidade na fila **Aguardando revisão**. Ela
   consulta os dados e os arquivos privados da unidade e então:
   - aprova; ou
   - registra uma lista não vazia de itens pendentes.
7. A decisão também é atômica e registra a arquiteta e o instante. A unidade
   aprovada fica apta a seguir para o agendamento; uma unidade com pendências
   não fica.

## API do cliente

| Método | Path | Efeito |
| --- | --- | --- |
| `POST` | `/briefing/{token}/api/submission` | Envia o rascunho para revisão; idempotente após o primeiro envio |
| `GET` | `/briefing/{token}/api/session` | Retorna `status`, `submittedAt`, `reviewedAt`, `missingItems`, `revision` e `readyForScheduling` |
| `PUT` | `/briefing/{token}/api/draft` | Somente em `DRAFT`; retorna `409 BRIEFING_LOCKED` depois do envio |
| `POST` | `/briefing/{token}/api/files` | Somente em `DRAFT`; retorna `409 BRIEFING_LOCKED` depois do envio |
| `GET` | `/briefing/{token}/api/files/{id}` | Continua permitido ao cliente autenticado, inclusive em revisão |

O endpoint de envio exige a mesma sessão de navegador do T04. O token sozinho,
outro cliente ou um navegador não verificado não enviam nem leem o briefing.

## API da arquiteta

As rotas continuam usando a identidade própria da arquiteta
(`Authorization: Bearer <credencial própria>`), nunca o token do painel de
atendimento humano e nunca o cookie do cliente.

| Método | Path | Efeito |
| --- | --- | --- |
| `GET` | `/api/briefing/architect/queue` | Fila durável da arquiteta, somente `AWAITING_REVIEW` |
| `GET` | `/api/briefing/architect/{briefingId}` | Materiais da unidade, somente se atribuída a ela |
| `GET` | `/api/briefing/architect/{briefingId}/files/{fileId}` | Arquivo privado, revalidando identidade e vínculo |
| `POST` | `/api/briefing/architect/{briefingId}/review` | Aprova ou registra pendências |

Corpo da decisão:

```json
{ "decision": "APPROVED", "missingItems": [] }
```

```json
{
  "decision": "CHANGES_REQUESTED",
  "missingItems": ["Falta uma foto da parede oposta."]
}
```

Regras:

- `APPROVED` exige lista de pendências vazia.
- `CHANGES_REQUESTED` exige ao menos um item não vazio, com limite de tamanho
  e quantidade.
- Repetir a mesma decisão é idempotente (`duplicate: true`).
- Tentar outra decisão depois de a unidade já ter sido decidida retorna
  `409 REVIEW_ALREADY_DECIDED`.
- Unidade não atribuída à arquiteta retorna `404`, inclusive ao tentar decidir.
- A fila não mistura unidades de cobranças conjuntas: cada
  `contractingUnitId` tem seu próprio estado e seus próprios arquivos.

## Aviso interno

- Desligado por padrão (`BRIEFING_REVIEW_NOTIFICATIONS_ENABLED=false`).
- Quando ligado, exige destinatário e base do painel; startup falha se faltar.
- Um único e-mail por envio. Reenvios da mesma requisição e submissões
  concorrentes não duplicam o aviso.
- O corpo contém apenas referência interna opaca, nome do serviço, instante do
  envio e o link privado `/painel/revisao?briefingId=...`.
- O link não carrega credencial, cookie, telefone, respostas, medidas, nome de
  arquivo ou qualquer anexo. A arquiteta autentica no painel com a própria
  credencial.
- Falha de SMTP não desfaz a fila nem duplica o aviso; fica registrada em log
  operacional sem conteúdo do cliente.

## Atomicidade e idempotência

- `DRAFT -> AWAITING_REVIEW` e `AWAITING_REVIEW -> APPROVED|CHANGES_REQUESTED`
  usam atualização condicional no MongoDB (`status` e versão), não
  leitura-depois-escrita.
- A edição do rascunho também é condicional: uma submissão concorrente não pode
  ser sobrescrita por um salvamento atrasado.
- O upload revalida o estado depois de gravar o arquivo e remove o arquivo se a
  unidade tiver sido enviada nesse intervalo.
- O teste de integração dispara seis envios concorrentes e comprova uma única
  transição, uma única revisão de fila e um único e-mail.

## Configuração

| Variável | Padrão | Uso |
| --- | --- | --- |
| `BRIEFING_REVIEW_NOTIFICATIONS_ENABLED` | `false` | Liga o aviso interno por SMTP |
| `BRIEFING_REVIEW_RECIPIENT` | vazio | Destinatário interno; obrigatório quando ligado |
| `BRIEFING_REVIEW_BASE_URL` | `http://localhost:4173` | Base do link privado do painel |
| `OPERATOR_PANEL_API_TOKEN` | vazio | Continua sendo o token do painel de atendimento humano, não da revisão |

O SMTP usa `spring.mail.*` e o remetente configurado em
`spring.mail.username`. Nenhum provedor pago é chamado por este ticket.

## Interface

- O briefing do cliente agora exibe o botão **Enviar para revisão**, bloqueia os
  campos após o envio e mostra **Aguardando revisão**, **Materiais aprovados**
  ou os itens pendentes.
- O painel React ganhou `/painel/revisao`. A arquiteta entra com a credencial
  própria, vê a fila **Aguardando revisão**, abre a unidade do link interno,
  consulta medidas, respostas e arquivos, e aprova ou registra pendências.
- O Nginx encaminha somente `/api/briefing/architect/` com o cabeçalho da
  arquiteta e sem cookies; as demais rotas de API continuam bloqueadas.

## Evidências automatizadas

- `BriefingReviewIntegrationTest`: integração pela API com MongoDB isolado em
  Testcontainers, identidades sintéticas e SMTP falso. Cobre:
  - rascunho e anexos sem aviso;
  - bloqueio por medidas/fotos ausentes e vídeo opcional;
  - envio, fila durável e retomada por navegador recém-verificado;
  - e-mail único, link privado e ausência de dados do cliente/arquivos;
  - rascunho bloqueado durante revisão e após aprovação;
  - aprovação/pendências por unidade e isolamento entre itens de cobrança
    conjunta;
  - arquiteta não atribuída, token do painel de atendimento e ausência de
    credencial;
  - validação de decisões e conflito após decisão;
  - concorrência de envios.
- `SmtpBriefingReviewNotifierTest`: transporte SMTP com `JavaMailSender` falso,
  conteúdo mínimo e falha de configuração.
- Playwright `briefing.spec.ts`: envio pelo celular, bloqueio por material
  ausente e estado em revisão.
- Playwright `architect-review.spec.ts`: fila, abertura do link interno,
  aprovação, pendências e recusa de credencial inválida.

## Fora do escopo e pendências

- Correção e reenvio do cliente: implementados no T06 (#75), em
  [`briefing-correcoes-t06.md`](briefing-correcoes-t06.md).
- Envio do link de agendamento e reserva no Google Agenda: T08 (#77).
- Modelos pagos da Meta e WhatsApp de saída: fora deste ticket.
- Identidade de produção da arquiteta continua não provisionada. O modo
  `local-simulated` é apenas demonstração local; `deny` continua o padrão.
- O destinatário e o App Secret/SMTP reais ainda dependem de provisionamento
  operacional. Sem eles, o aviso fica desligado ou falha fechado.
- O recorte usa um destinatário interno configurado, como o T07. Roteamento de
  e-mail por arquiteta atribuída depende da identidade de produção e não foi
  inventado aqui.
- O aviso é no máximo uma vez por envio. Se o processo cair entre a transição
  atômica e o envio do e-mail, a fila permanece correta e o aviso não é
  reenviado automaticamente; uma recuperação durável de avisos fica para a
  operação.
- Não há expurgo nem retenção nova neste ticket; valem as regras do T04/T10.
