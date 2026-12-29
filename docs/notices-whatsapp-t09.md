# Avisos transacionais do WhatsApp — T09

Implementação do ticket [#78](https://github.com/urbana-do-brasil/urbana-connect/issues/78)
sob a especificação [#69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).
O recorte entrega **somente** os três avisos transacionais do MVP:

| Caminho | Gatilho durável | Conteúdo permitido |
| --- | --- | --- |
| `PAYMENT_APPROVED` | liberação integral da cobrança (#70/#71) | link do briefing da unidade correta |
| `CORRECTION_REQUESTED` | decisão humana `CHANGES_REQUESTED` (#75) | link do briefing da mesma unidade para corrigir |
| `BRIEFING_APPROVED` | handoff durável de unidade aprovada (#77) | link da agenda da unidade aprovada |

Nenhum aviso de campanha, lembrete, promoção, saldo ou falha operacional é
criado por este recorte. O enum `NoticeKind` contém exatamente esses três
valores.

## Textos definidos para o MVP

Preparar três modelos candidatos à categoria **Utilidade**, em `pt_BR`. Usar
os três parâmetros de corpo já suportados pelo transporte: `{{1}}` para o
serviço, `{{2}}` para o ambiente e `{{3}}` para o link.

| Nome proposto | Corpo |
| --- | --- |
| `urbana_pagamento_aprovado` | O pagamento de {{1}} para {{2}} foi confirmado. Abra sua ficha para enviar as informações do espaço. Link: {{3}}. |
| `urbana_correcao_solicitada` | A arquiteta pediu ajustes na ficha de {{1}} para {{2}}. Abra a ficha para ver o que precisa corrigir. Link: {{3}}. |
| `urbana_briefing_aprovado` | A arquiteta aprovou a ficha de {{1}} para {{2}}. Escolha um horário para a conversa. Link: {{3}}. |

Os nomes são propostas, não identificadores configurados. Confirmar categoria,
aprovação e custo no provedor antes de habilitar o envio pago. Enquanto isso,
usar envio simulado nos testes e manter o comportamento existente na janela
de atendimento.

## Consentimento separado dos termos

- `NoticePreferenceService.offer` registra que a escolha foi apresentada junto
  aos termos, mas **não** é chamado pelo aceite. Aceitar termos nunca cria
  permissão.
- A escolha é por unidade de contratação e exige evidência explícita:
  `NOTICE_OPT_IN`/`NOTICE_OPT_OUT` (botões dedicados) ou as frases
  `AVISOS SIM` / `AVISOS NÃO`. Um “sim” isolado, silêncio, reação ou aceite dos
  termos não altera a decisão.
- A retirada (`WITHDRAWN`) é durável e verificada novamente imediatamente antes
  do envio de avisos sujeitos à preferência. A entrega do link de agendamento
  (`BRIEFING_APPROVED`) é uma etapa obrigatória do serviço e segue mesmo sem
  opt-in ou após a retirada ([#126](https://github.com/urbana-do-brasil/urbana-connect/issues/126)).
  O link continua sujeito à aprovação da ficha e à disponibilidade do canal.
- Uma retirada explícita é registrada antes dos gates de atendimento humano e de
  saldo de inferência. Assim, uma conversa pausada ou um saldo esgotado não
  preserva uma autorização antiga. Esse registro não gera resposta automática,
  não muda a posse da conversa e não alcança outra unidade; o opt-in continua
  seguindo o fluxo conversacional normal.
- Oferta repetida não sobrescreve uma decisão já registrada. Uma nova unidade
  exige nova oferta e nova escolha.

Quando o serviço está ligado, o orquestrador acrescenta a oferta à mensagem em
que os termos são apresentados, sem depender do resultado de `prepare_terms`, e
consome a resposta dedicada sem chamar o modelo. A oferta não depende de IA para
ser registrada.

## Janela, modelo e custo

A janela de atendimento é uma única política do outbox
(`NOTICES_CUSTOMER_SERVICE_WINDOW`, 24 h desde o último inbound). O T08 não
mantém uma segunda configuração: ele delega os gates de humano, saldo, janela e
destinatário a este mesmo outbox.

Dentro da janela, o aviso usa texto livre. Fora dela, o envio só ocorre quando
**todas** as condições locais estão explícitas:

1. `urbana.notices.billed-template-send-enabled=true`;
2. nome, idioma e categoria do modelo preenchidos;
3. `approved=true` (aprovação já validada pela operação junto à Meta);
4. `cost-verified=true`, custo positivo e moeda preenchidos;
5. autorização registrada pelo cliente (`GRANTED`) para a unidade, quando o
   envio estiver sujeito à preferência de avisos.

Sem qualquer uma delas, o aviso permanece pendente com `WAITING_WINDOW` e é
reenviado como texto livre quando um novo inbound reabrir a janela. Nenhum nome
real de modelo, custo ou categoria é inventado neste repositório: os valores são
vazios e `false` por padrão. Este ticket não cria, submete ou aprova modelos e
não ativa envio cobrado.

## Silêncio, posse humana e topologia

- Atendimento humano (`ReceptionMode.HUMAN`) suprime qualquer aviso. A
  rechecagem final roda **dentro do mesmo `ReceptionTurnCoordinator` por
  contato** usado pelo takeover humano, pelo painel do operador e pelas demais
  escritas de posse. O envio não começa enquanto o lock do contato estiver com
  uma escrita concorrente.
- Esse coordenador é **JVM-local**. A topologia suportada é
  `NOTICES_OWNERSHIP_TOPOLOGY=jvm-local`; `clustered` é recusado no dispatch
  (`OWNERSHIP_TOPOLOGY_UNSUPPORTED`) e a ausência do coordenador falha fechada
  (`OWNERSHIP_COORDINATOR_UNAVAILABLE`). Não há alegação de segurança entre
  processos; uma implantação com múltiplas instâncias precisa de um
  coordenador distribuído real antes de habilitar o envio.
- Saldo de inferência esgotado (`AiFundsGate.paidInferenceAllowed=false`)
  suprime o aviso. Não existe aviso de saldo para o cliente; o alerta continua
  sendo interno e por e-mail.
- O corpo do aviso contém apenas nome do serviço, ambiente e o link exigido.
  Respostas, medidas, observações, nomes de arquivo, bytes de mídia, telefone e
  identificadores internos não entram no canal, no prompt de IA nem em logs.
- O link do briefing é um **localizador**, nunca autorização. A sessão do
  briefing continua exigindo o desafio pelo WhatsApp da contratação; uma cópia
  do link não abre respostas nem anexos.
- O link é guardado cifrado (AES-256-GCM) em `briefing_locators` e só é
  decifrado no momento do envio. O token bruto não é gravado no outbox, no
  log nem no documento do aviso. Sem chave configurada, a feature não inicia.

## Retenção e expurgo (#79)

- Antes de qualquer decifração de localizador ou uso do link da agenda, o gate
  consulta o tombstone durável de retenção da unidade. `DISPOSING` e `DISPOSED`
  cancelam o aviso pendente (`BRIEFING_DISPOSING`/`BRIEFING_DISPOSED`) sem
  enviar e sem decifrar o link.
- Avisos de correção são cancelados quando a revisão atual difere da revisão do
  aviso, quando o briefing sumiu ou quando o estado não é mais
  `CHANGES_REQUESTED` (`STALE_CORRECTION_*`).
- Avisos de aprovação são cancelados quando a revisão não está mais
  `APPROVED` no leitor durável (`STALE_BRIEFING_APPROVAL`); o link da agenda
  armazenado no aviso não é usado.
- Quando o tombstone `DISPOSING` vence, o listener estreito do #79 cancela
  somente avisos `PENDING`/`CLAIMED` daquela cobrança/unidade e apaga **somente**
  o localizador cifrado exato (`briefing_locators`). Outra unidade, termos,
  pagamentos e o restante do briefing não são tocados. `SENDING`/`UNKNOWN` não
  são cancelados localmente porque o provedor pode já ter aceitado; o gate
  final continua sendo a autoridade.
- A falha do listener é registrada e não converte o expurgo em sucesso falso:
  o tombstone continua bloqueando leitura e o gate de aviso continua fechado.

## Outbox e recuperação

`operational_notices` é o outbox durável. O ciclo é:

```
PENDING -> CLAIMED -> SENDING -> SENT
                    \-> PENDING (rejeição conhecida)
                    \-> UNKNOWN (aceitação incerta)
```

- A claim é um compare-and-set com `claimId`, `version` e lease. O transporte só
  é chamado depois de `SENDING`; duas execuções concorrentes não duplicam o
  envio.
- Claim expirada antes de `SENDING` volta para `PENDING` com segurança, pois o
  provedor ainda não foi chamado. `SENDING` expirado vira `UNKNOWN`; nunca há
  reenvio cego.
- Rejeição conhecida volta para `PENDING` e todo despacho automático (inclusive
  o reconciliador de agendamento) aplica o intervalo de `send-timeout` antes de
  tentar novamente, sem alterar o handoff durante a espera (`RETRY_BACKOFF`).
- `resolveUnknown` é o seam do operador: registra `SENT` somente depois de
  confirmação externa, ou cancela com referência. Não envia nada.
- Um aviso de aprovação (`BRIEFING_APPROVED`) cancelado pela regra antiga de
  consentimento (`CONSENT_WITHDRAWN`) é rearmado uma vez para `PENDING` quando
  o handoff ainda está na fila. Cancelamentos por expurgo, revisão obsoleta ou
  decisão do operador continuam terminais.
- **Consulta de agenda no chat (#126).** Com o agendamento habilitado, uma
  pergunta explícita sobre link, entrega ou status da agenda é respondida pelo
  backend com o estado durável do handoff daquele contato e conversa, sem
  chamar o modelo nem reenviar a ficha. O link só aparece quando o canal aceitou
  o envio (`HANDOFF_READY` ou `sentAt` registrado); nesse caso a resposta do
  canal recupera o link da unidade correta e o transcript guarda só a versão
  sem URL. Unidades pendentes ou bloqueadas recebem o estado real e uma
  orientação de recuperação, nunca o link ou a confirmação de envio. Uma
  afirmação do modelo de que o link já foi enviado também é substituída por
  esse estado quando o canal ainda não confirmou o encaminhamento.
- Perguntas gerais de horário de atendimento e de quando será possível agendar
  antes da compra continuam com o Hermes, assim como mensagens que misturam
  consulta de agenda com intenção de compra ou transferência humana. Elas não
  são interceptadas pela resposta determinística de agenda (#106 e #118).
- A consulta de agenda usa o pedido atual da conversa e, quando o cliente cita
  uma unidade ou ambiente, responde somente por ela; uma unidade pendente ou
  sem handoff não expõe o link de outra unidade nem de compra anterior. Ambiente
  composto exige o nome completo e nome curto não responde por ambiente
  composto: “Sala” não cobre “Sala de jantar”, e menção parcial ou ambígua, como
  “da sala” com “Sala de estar” e “Sala de jantar”, não retorna link; cortesia
  no fim do pedido não altera o nome exato. Ambientes numerados preservam os
  números na comparação: “Sala 1”, “Sala 2” e “Sala 10” são unidades distintas
  e nunca caem no link umas das outras. Sem pedido no gateway,
  a consulta considera a unidade atual da conversa para não varrer o histórico;
  o fallback legado pela conversa permanece apenas sem identificador de unidade.
  Consulta genérica recebe o estado seguro das unidades do pedido atual. Canal e
  simulador usam a mesma seleção pela revisão mais recente do handoff. Em modo
  humano, a consulta de agenda permanece em silêncio e a consulta “status do
  atendimento” continua com a resposta única da #118.
- O aviso aprovado atualiza o handoff com **uma** transição atômica
  (`QUEUED -> HANDOFF_READY`, com `sentAt` e `handoffReadyAt`). Se o processo
  cair entre o aceite do provedor e essa transição, o próximo ciclo encontra o
  aviso `SENT` e promove o handoff sem chamar o provedor de novo.
- O caminho antigo de `SchedulingLinkSender` não é mais usado para envio. Sem o
  outbox, o handoff fica `QUEUED` com `NOTICE_OUTBOX_DISABLED`; não existe envio
  direto sem claim.

## Configuração (default-off)

| Variável | Padrão | Uso |
| --- | --- | --- |
| `NOTICES_ENABLED` | `false` | Liga o outbox e o consentimento |
| `NOTICES_DISPATCH_ENABLED` | `false` | Liga a tentativa automática |
| `NOTICES_BILLED_TEMPLATE_SEND_ENABLED` | `false` | Único interruptor global de modelo cobrado |
| `NOTICES_TRANSPORT` | `disabled` | `meta` seleciona o adaptador HTTP da Meta; qualquer outro valor falha |
| `NOTICES_META_API_VERSION` | `v25.0` | Versão oficial do Graph usada no path |
| `NOTICES_META_CONNECT_TIMEOUT` | `5s` | Timeout de conexão do adaptador |
| `NOTICES_META_REQUEST_TIMEOUT` | `10s` | Timeout de leitura do adaptador |
| `WHATSAPP_PHONE_NUMBER_ID` | vazio | ID do número de negócio reutilizado por `NOTICES_TRANSPORT=meta` |
| `WHATSAPP_ACCESS_TOKEN` | vazio | Token do número de negócio; nunca é logado |
| `NOTICES_LOCATOR_KEY` | vazio | Chave AES-256 em base64; obrigatória quando ligado |
| `NOTICES_OWNERSHIP_TOPOLOGY` | `jvm-local` | Única topologia suportada; `clustered` falha fechado |
| `NOTICES_CUSTOMER_SERVICE_WINDOW` | `24h` | Janela usada no gate |
| `NOTICES_CLAIM_LEASE` | `30s` | Lease da claim antes do provedor |
| `NOTICES_SEND_TIMEOUT` | `2m` | Recuperação de `SENDING` e espera após rejeição |
| `NOTICES_TEMPLATE_*_NAME` | vazio | Nome aprovado, fornecido localmente |
| `NOTICES_TEMPLATE_*_APPROVED` | `false` | Aprovação validada pela operação |
| `NOTICES_TEMPLATE_*_COST_VERIFIED` | `false` | Custo conferido pela operação |
| `NOTICES_TEMPLATE_*_VERIFIED_COST` | `0` | Custo positivo conferido |
| `NOTICES_TEMPLATE_*_COST_CURRENCY` | `USD` | Moeda do custo conferido |

O transporte de produção é `MetaNoticeTransport`, mas ele só é montado quando
`NOTICES_TRANSPORT=meta`. Sem essa escolha explícita, o bean continua sendo
`DisabledNoticeTransport`, que rejeita com `DELIVERY_NOT_CONFIGURED` e nunca
chama a Meta. Selecionar `meta` sem `WHATSAPP_PHONE_NUMBER_ID` válido,
`WHATSAPP_ACCESS_TOKEN` válido, versão oficial do Graph e timeouts positivos
falha a inicialização; não existe fallback silencioso para envio. O host é fixo
em `https://graph.facebook.com` no código, sem chave de configuração que o
redirecione. Testes usam um servidor HTTP local ou um transporte gravador.
Nenhuma credencial real, chamada à Meta/Google, criação de modelo, cobrança ou
mensagem externa é exercitada.

## Contrato HTTP do adaptador Meta

O adaptador usa somente a Messages API oficial
(`POST /{Version}/{Phone-Number-ID}/messages`) documentada em
<https://developers.facebook.com/docs/whatsapp/cloud-api/reference/messages> e
<https://developers.facebook.com/documentation/business-messaging/whatsapp/templates/overview>.
A versão padrão é `v25.0`, a mais recente exposta pela referência da WhatsApp
Cloud API na implementação; ela é validada por formato e pode ser trocada por
outra versão oficial sem alterar o host.

- **Texto livre:** só recebe `FREE_TEXT` depois que o gate durável confirmou a
  janela. O payload é `text.body` com `preview_url=false`; o adaptador nunca
  transforma texto em modelo nem modelo em texto.
- **Modelo:** só recebe `TEMPLATE` depois do gate de janela, autorização,
  categoria, custo e interruptor cobrado. Antes de chamar a Meta, o adaptador
  reconfere nome e idioma contra `NoticeTemplateCatalog.approved`, que exige
  `billed-template-send-enabled`, aprovação local, custo positivo e moeda. Uma
  divergência vira rejeição conhecida sem chamada de rede.
- **Aceite não é entrega:** `2xx` significa que a Meta aceitou a requisição para
  processamento; o outbox registra `SENT` nesse limite. Entrega e leitura só
  seriam conhecidas por webhooks de status, fora deste recorte.
- **Rejeição conhecida:** `400`, `401`, `403`, `404`, `422`, `429` e demais
  `4xx` retornam `REJECTED` com código limitado (`META_REQUEST_REJECTED`,
  `META_AUTH_REJECTED`, `META_RATE_LIMITED`, `META_HTTP_<status>`). O
  reconciliador aplica o intervalo de `send-timeout` antes de nova tentativa.
- **Resultado incerto:** `5xx`, `408`, timeout, falha de I/O e redirecionamento
  retornam `UNKNOWN` (`META_SERVER_ERROR`, `META_TIMEOUT`, `META_IO_ERROR`,
  `META_UNEXPECTED_REDIRECT`). O adaptador não repete a chamada; a resolução é
  manual pelo seam `resolveUnknown`.
- **Privacidade:** nenhum log contém token, destinatário, corpo, localizador,
  parâmetros de modelo ou payload de erro do provedor. A resposta é usada
  apenas para extrair o id da mensagem; corpo ilegível em `2xx` vira aceite sem
  id, nunca reenvio.

## Evidências automatizadas

```bash
cd apps/urbana-connect-api
JAVA_HOME=/tmp/opencode/urba-mvp69/toolchain/jdk21 ./gradlew test \
  --tests 'br.com.urbana.connect.application.notice.*' \
  --tests 'br.com.urbana.connect.infrastructure.notice.*' \
  --tests 'br.com.urbana.connect.application.scheduling.SchedulingHandoffIntegrationTest'
```

- `NoticePreferenceServiceTest`: aceite de termos não concede; oferta não
  sobrescreve decisão; retirada exige evidência; vocabulário dedicado; escopo
  por unidade; escolha antes da oferta falha.
- `OperationalNoticeServiceTest`: texto livre na janela; silêncio não envia;
  retirada cancela; janela fecha/abre; modelo incompleto não envia; modelo
  aprovado e custo verificado envia só modelo; humano e saldo suprimem; claim
  concorrente chama o provedor uma vez; `UNKNOWN` não reenvia; rejeição
  conhecida pode ser retentada; aprovado usa o link da agenda.
- `LocatorCipherTest`: ida e volta AES-GCM, ciphertext sem URL e rejeição de
  adulteração/chave inválida.
- `MetaNoticeTransportTest` (servidor HTTP local, credenciais fictícias):
  payload oficial de texto e de modelo; modelo não autorizado, sem aprovação,
  sem custo verificado, sem interruptor cobrado ou com nome/idioma divergente
  é rejeitado sem chamada; configuração ausente/inválida falha fechada; `4xx`
  é rejeição conhecida; `5xx`, `408`, timeout e redirecionamento são `UNKNOWN`
  sem retry; `2xx` sem id continua aceite, não entrega; logs não contêm token,
  destinatário, corpo, localizador, parâmetros ou payload do provedor.
- `NoticeConfigurationTest`: o padrão continua `DisabledNoticeTransport`;
  `META` sem credenciais válidas falha na inicialização; `META` válido monta o
  adaptador de produção.
- `OperationalNoticeIntegrationTest` (API, MongoDB isolado, Asaas fake,
  transporte fake): Pix pago envia o localizador da unidade correta e o banco
  não contém a URL em claro; correção reutiliza o link da mesma unidade sem
  vazar conteúdo; aprovação usa o link da agenda e recupera um handoff
  `QUEUED` já com aviso `SENT` sem novo envio; takeover humano antes do envio
  mantém `QUEUED`/`HUMAN_PAUSE`; duas unidades não trocam links; retirada não
  bloqueia compra nem liberação.
- `SchedulingHandoffIntegrationTest`: o fluxo T08 foi adaptado ao outbox e
  continua cobrindo unidade pendente, pausa humana, saldo, janela, dedupe,
  recuperação e autorização da arquiteta.
- `OperationalNoticeSafetyIntegrationTest` (Mongo isolado, transporte fake,
  relógio simulado): tombstone `DISPOSING` bloqueia sem expurgo físico;
  `DISPOSED` cancela aviso pendente; localizador cifrado exato é apagado e o de
  outra unidade permanece; aviso de pagamento/correção/aprovação não envia após
  descarte, inclusive com link de agenda; revisões antigas de correção e
  aprovação são canceladas.
- `OperationalNoticeServiceTest` cobre ainda o gate antes do decrypt, topologia
  não suportada, ausência do coordenador e takeover concorrente sob o lock do
  contato.

## Gates de lançamento ainda abertos

- Aprovação, categoria, custo real e retirada de autorização dos três modelos
  precisam ser validados com a Meta; nenhum valor real está configurado.
- Provisionar a chave `NOTICES_LOCATOR_KEY` em homologação e proteger o segredo
  no cofre do ambiente.
- Provisionar `WHATSAPP_PHONE_NUMBER_ID`/`WHATSAPP_ACCESS_TOKEN` do número de
  homologação e exercitar `NOTICES_TRANSPORT=meta` com números autorizados; o
  adaptador está implementado, mas permanece desligado em todos os ambientes.
- Validar em homologação o aceite da Meta e o comportamento real de `4xx`
  versus `5xx`/timeout; a suíte local usa apenas servidor HTTP falso.
- Definir a identidade/rota do operador para consultar e resolver `UNKNOWN` no
  painel. O seam de aplicação existe, mas não há endpoint HTTP novo neste
  ticket.
- Se a operação evoluir para múltiplas instâncias, substituir o coordenador
  JVM-local por um lock distribuído real. Até lá, manter
  `NOTICES_OWNERSHIP_TOPOLOGY=jvm-local` e uma única instância de envio.
- A retenção não compartilha o lock por contato: o gate lê o tombstone antes da
  decifração e novamente imediatamente antes do envio, mas uma corrida entre o
  commit do tombstone e a chamada do provedor não tem ordenação distribuída.
  O estado `SENDING` continua sendo tratado como incerto e nunca é reenviado
  cegamente.
- Confirmar em homologação que o link do briefing continua exigindo o desafio
  do WhatsApp e que uma cópia do link não autoriza conteúdo.
- A autenticação do briefing permanece fora deste ticket; nenhuma regra de
  acesso foi alterada.
