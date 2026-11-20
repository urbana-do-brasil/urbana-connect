# Correção do briefing — T06

Implementação do ticket [#75](https://github.com/urbana-do-brasil/urbana-connect/issues/75)
sob a especificação [#69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).
Este recorte começa no fim do T05: a arquiteta registrou pendências e o cliente
precisa corrigir ou acrescentar **somente** os itens pedidos, reenviar a unidade
para uma nova revisão e aguardar uma nova aprovação antes de qualquer
agendamento.

## Escopo entregue

- A arquiteta escolhe, na mesma decisão de `CHANGES_REQUESTED`, quais itens o
  cliente pode editar. A orientação em texto continua sendo exibida ao cliente.
- O cliente corrige apenas os campos liberados; qualquer tentativa de alterar
  outro campo ou anexo falha com `409 BRIEFING_FIELD_NOT_REQUESTED` e não muda o
  estado persistido.
- Quando fotos ou vídeo foram liberados, o cliente pode acrescentar arquivos ou
  **substituir um arquivo existente específico** pelo próprio identificador.
  A substituição mantém o slot, o tipo e o limite de mídia, e deixa de servir o
  conteúdo antigo.
- O reenvio é uma transição atômica de `CHANGES_REQUESTED` para
  `AWAITING_REVIEW`, incrementa a revisão, limpa as pendências e devolve a
  unidade à fila da arquiteta.
- Cada nova revisão gera no máximo um aviso interno à arquiteta, pelo mesmo
  canal privado do T05, sem dados do cliente, respostas, medidas ou anexos.
- `readyForScheduling` continua `false` em `CHANGES_REQUESTED` e em
  `AWAITING_REVIEW`; só uma nova aprovação humana o torna `true`.
- O cliente recebe a orientação de correção por um seam simulado e não
  direcionado ao cliente. Nenhum WhatsApp real, modelo pago ou chamada à Meta
  é feito por este ticket.
- Não há alteração no fluxo de aprovação para agenda (#77). Este ticket apenas
  preserva a regra de que uma unidade corrigida não está pronta para agendar
  antes da nova aprovação.

## Fluxo

1. A unidade entra em `AWAITING_REVIEW` pelo T05.
2. A arquiteta registra uma decisão `CHANGES_REQUESTED` com:
   - ao menos um item de orientação em texto; e
   - ao menos um campo editável.
3. A unidade passa a `CHANGES_REQUESTED`. O cliente vê a orientação e só os
   campos escolhidos ficam habilitados.
4. O cliente salva a correção e/ou acrescenta fotos/vídeo quando esses itens
   foram liberados.
5. **Reenviar para revisão** transiciona a unidade para `AWAITING_REVIEW` na
   revisão seguinte. A arquiteta recebe um único aviso interno por revisão.
6. A arquiteta precisa aprovar novamente. Até lá, a unidade não está pronta para
   o agendamento.

## Campos de correção

| Campo | O que libera no formulário |
| --- | --- |
| `ENVIRONMENT_NAME` | Nome do ambiente |
| `MEASUREMENTS` | Largura, comprimento e pé-direito |
| `NOTES` | Observações |
| `PHOTOS` | Envio de novas fotos (os arquivos existentes permanecem) |
| `VIDEO` | Envio de vídeo; o vídeo passa a ser obrigatório no reenvio |

Os campos são explícitos e normalizados pela API. A ordem não altera a decisão.

## API do cliente

| Método | Path | Efeito |
| --- | --- | --- |
| `GET` | `/briefing/{token}/api/session` | Retorna `status`, `missingItems`, `correctionFields`, `revision` e `readyForScheduling` |
| `PUT` | `/briefing/{token}/api/draft` | Em `DRAFT`, salva o rascunho; em `CHANGES_REQUESTED`, salva apenas os campos liberados |
| `POST` | `/briefing/{token}/api/files` | Em `DRAFT`, aceita fotos/vídeo; em `CHANGES_REQUESTED`, somente o tipo liberado |
| `PUT` | `/briefing/{token}/api/files/{fileId}` | Substitui o conteúdo de um anexo existente do tipo liberado; mantém o mesmo identificador de slot |
| `POST` | `/briefing/{token}/api/submission` | Em `DRAFT`, envia; em `CHANGES_REQUESTED` com campos liberados, cria a nova revisão |
| `GET` | `/briefing/{token}/api/files/{id}` | Continua permitido ao cliente autenticado; passa a servir o conteúdo substituto quando o slot foi trocado |

A sessão de navegador confirmada pelo WhatsApp da contratação continua
obrigatória. O token do link, sozinho, não autoriza nenhuma operação.

Erros novos:

- `409 BRIEFING_FIELD_NOT_REQUESTED` com `fields` contendo o(s) campo(s)
  tentados, por exemplo `["notes"]`.
- `409 BRIEFING_CORRECTION_NOT_AVAILABLE` quando a decisão antiga tem apenas
  texto e nenhum campo liberado.
- `409 BRIEFING_INCOMPLETE` com `missingItems` quando falta o vídeo liberado ou
  outro requisito do serviço.
- `409 BRIEFING_FILE_CHANGED` quando o slot ou o estado da correção mudou desde
  a leitura; o cliente deve recarregar antes de tentar novamente.
- `PUT` em unidade de outra sessão, arquivo de outra unidade ou arquivo
  inexistente retorna `404`, sem revelar a existência do anexo.

## API da arquiteta

`POST /api/briefing/architect/{briefingId}/review` aceita o campo adicional
`correctionFields`:

```json
{
  "decision": "CHANGES_REQUESTED",
  "missingItems": ["Confirme a largura da parede.", "Envie um vídeo curto."],
  "correctionFields": ["MEASUREMENTS", "VIDEO"]
}
```

Regras:

- `APPROVED` continua exigindo `missingItems` vazio e não aceita campos de
  correção.
- `CHANGES_REQUESTED` continua exigindo ao menos um item de texto.
- `correctionFields` é opcional para compatibilidade com o contrato do T05.
- Repetir a mesma decisão, com os mesmos itens e campos, é idempotente.
- Uma decisão diferente depois de a unidade já ter sido decidida continua
  retornando `409 REVIEW_ALREADY_DECIDED`.
- O painel `/painel/revisao` exige ao menos um campo marcado antes de registrar
  pendências. O painel também mostra os campos liberados no histórico.

## Imutabilidade e limites

- Uma correção não pode alterar campo não liberado, nem acrescentar ou
  substituir foto/vídeo de tipo não liberado.
- O cliente pode **acrescentar** arquivos do tipo pedido ou **substituir** um
  arquivo existente daquele tipo. Não existe exclusão geral de anexo, remoção
  de slot, troca de tipo ou ampliação de mídia.
- A substituição mantém o mesmo identificador de slot e o mesmo tipo. A API
  valida tamanho, tipo por magic bytes, briefing e versão do slot.
- O conteúdo antigo deixa de ser referenciado e servido assim que a atualização
  condicional vence. A remoção física do objeto antigo é best-effort imediata;
  se ela falhar, o objeto fica órfão para a rotina de retenção/expurgo, sem
  acesso pela aplicação. Os testes usam somente o diretório temporário isolado.
- Se o limite de fotos/vídeo já estiver cheio, o acréscimo falha pelo limite
  existente, mas a substituição de um slot existente continua disponível.
- O rascunho e os anexos continuam bloqueados em `AWAITING_REVIEW` e `APPROVED`.
- Nenhuma unidade é agendada por este ticket.

## Avisos e privacidade

- Aviso interno da arquiteta: reaproveita `BriefingReviewNotifier`/SMTP do T05.
  Um aviso por transição de revisão, com referência opaca, serviço, instante e
  link do painel. Não contém telefone, token, respostas, medidas ou arquivos.
- Orientação ao cliente: o seam `BriefingCorrectionNotifier` recebe apenas
  `briefingId`, revisão, campos liberados e instante. A implementação
  `LocalSimulatedBriefingCorrectionNotifier` guarda uma lista limitada em
  memória para demonstração e teste; não há endpoint HTTP para ela.
- O envio real de WhatsApp/modelo aprovado, a resolução do contato e a
  reutilização do link já autorizado pertencem ao ticket de despacho de avisos
  (#78). Este ticket não liga nem cobra template pago.
- Como o link privado é persistido apenas como hash, este recorte não tenta
  reconstruí-lo nem cria um novo link. O aviso simulado não carrega token.

## Atomicidade e idempotência

- Salvar correção usa atualização condicional por `status=CHANGES_REQUESTED` e
  `version` lida pelo chamador.
- Reenviar usa atualização condicional por `status=CHANGES_REQUESTED` e
  `version`, incrementando `revision` uma única vez.
- Se um envio concorrente vencer a corrida, as demais chamadas leem
  `AWAITING_REVIEW` e retornam o mesmo estado sem novo aviso.
- O teste de integração dispara seis reenvios concorrentes e comprova uma única
  transição e um único e-mail adicional.
- O upload revalida o estado depois de gravar o arquivo e remove o arquivo se a
  unidade tiver sido reenviada ou se o tipo não estiver mais liberado.
- A substituição revalida a versão do briefing e usa compare-and-set na versão
  e na chave de armazenamento do anexo. Um perdedor da corrida recebe
  `BRIEFING_FILE_CHANGED`, e o arquivo temporário novo é removido.
- O teste de integração também cobre concorrência de substituições do mesmo
  slot e confirma que somente candidatos completos podem permanecer.

## Configuração

| Variável | Padrão | Uso |
| --- | --- | --- |
| `BRIEFING_CORRECTION_NOTIFICATIONS_MODE` | `disabled` | `simulated` registra o aviso apenas em memória; nunca envia WhatsApp |

As demais variáveis do briefing, identidade local da arquiteta, SMTP e painel
continuam as do T04/T05.

## Lacuna de viabilidade declarada

O contrato aceito no T05 representa as pendências como texto livre. Texto livre
não permite saber, com segurança, qual campo o cliente pode alterar. Para não
inferir permissão a partir de prosa, este ticket adiciona o contrato compatível
`correctionFields`, opcional na requisição e presente na resposta.

- Revisões novas feitas pelo painel sempre enviam os campos.
- Uma revisão antiga/de outro cliente que envie apenas texto continua aceita,
  mas o cliente não recebe permissão de edição: a unidade permanece bloqueada
  com `BRIEFING_CORRECTION_NOT_AVAILABLE`.
- Não há heurística por palavra-chave nem liberação total por padrão. Uma
  revisão antiga sem campos precisa de uma nova decisão operacional para ser
  corrigível; não foi criado endpoint de emenda de revisão neste recorte.

## Evidências automatizadas

- `BriefingReviewIntegrationTest` (API, MongoDB isolado em Testcontainers,
  identidades sintéticas, SMTP falso e simulador em memória):
  - correção de medidas liberada, com bloqueio de ambiente, observações e foto
    não pedidos;
  - preservação de conteúdo e do mesmo anexo após salvar a correção;
  - reenvio para `AWAITING_REVIEW` na revisão 2, sem prontidão para agenda;
  - um novo aviso interno por revisão, sem dados do cliente, e idempotência do
    reenvio repetido;
  - nova aprovação humana como única forma de voltar a `readyForScheduling`;
  - vídeo solicitado: bloqueio enquanto ausente, upload permitido e foto
    anterior preservada;
  - substituição de vídeo com cota cheia, limite de tamanho, remoção do conteúdo
    antigo e preservação da foto não liberada;
  - substituição recusada entre unidades, para tipo não liberado e para
    conteúdo incompatível;
  - compare-and-set da versão do anexo e concorrência de substituições;
  - revisão só com texto: correção falha fechada e nenhum aviso simulado;
  - concorrência de seis reenvios com uma única transição e um único e-mail.
- Playwright `briefing.spec.ts` (viewport móvel, HTML/CSS/JS reais com APIs
  simuladas): campos não liberados desabilitados, medidas/vídeo liberados,
  correção salva, vídeo acrescentado, **vídeo existente substituído com a cota
  cheia**, reenvio e estado final em revisão; além do estado só-texto bloqueado
  sem controles de substituição.
- Vitest/Testing Library `ArchitectReviewApp.test.tsx` e
  `architectClient.test.ts`: seleção obrigatória de campos, corpo da decisão e
  exibição do histórico.
- Playwright `architect-review.spec.ts`: exigência de campo editável e
  exibição dos campos liberados.

Os testes de API foram escritos antes da implementação e falharam inicialmente
por ausência de `correctionFields` e das transições de correção; a suíte foi
executada novamente após a implementação.

## Fora do escopo e pendências

- Envio real de WhatsApp, templates pagos e despacho de avisos: #78/T09.
- Aprovação para agenda e reserva no Google Agenda: #77, sem alteração neste
  ticket.
- Exclusão geral de anexos, remoção de slot, troca de tipo e inspeção de
  qualidade dos arquivos. A substituição só existe para um slot identificado e
  do tipo liberado.
- Emenda de uma revisão antiga que não liberou campos.
- Expurgo/retenção: valem as regras do T04/T10.
- Identidade de produção da arquiteta e provisionamento de SMTP/WhatsApp
  continuam pendências operacionais dos tickets anteriores.
