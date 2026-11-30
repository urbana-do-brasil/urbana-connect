# Briefing privado — T04

Implementação do ticket [#73](https://github.com/urbana-do-brasil/urbana-connect/issues/73)
sob a especificação [#69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).

> Evolução: o [#74](https://github.com/urbana-do-brasil/urbana-connect/issues/74)
> adiciona o envio para revisão, a fila da arquiteta e o aviso interno. Consulte
> [`briefing-review-t05.md`](briefing-review-t05.md). Os formulários oficiais
> passaram a substituir o provisório de Interiores; consulte
> [`briefing-formularios-oficiais.md`](briefing-formularios-oficiais.md). O T04
> permanece como registro do recorte de preenchimento e retomada.

## Escopo entregue

- Briefing web responsivo para uma Decor Interiores, sem conta de cliente, aceitando o link de uma cobrança de unidade única ou de um item de cobrança conjunta do #71.
- Locator `/briefing/{token}` não autentica sozinho. Em navegador novo, o
  cliente confirma pelo WhatsApp da contratação e recebe uma sessão vinculada
  ao navegador.
- Rascunho de respostas e medidas, fotos privadas e vídeo opcional, retomáveis
  pelo mesmo link no mesmo navegador.
- Acesso separado da arquiteta responsável, com identidade própria e
  `default-deny`.
- Nenhum envio para revisão, aprovação ou notificação: isso pertence ao T05.
- Nenhuma chamada a Asaas, Meta/WhatsApp, SMTP, OpenRouter ou qualquer LLM.
- O link de item conjunto do #71 usa a mesma projeção de acesso pago, sem uma
  segunda consulta de cobrança no T04.

## Fluxo de acesso

1. O pagamento precisa estar em `RELEASED` na cobrança do link.
2. O link sozinho retorna apenas a página de confirmação. Ele não contém
   formulário, rascunho, anexo ou dados do cliente.
3. A página cria um cookie `BRIEFING_BROWSER` (`HttpOnly`, `SameSite=Strict`,
   `Path=/briefing`). O banco guarda somente o hash do valor.
4. `POST /briefing/{token}/api/verification` gera um código
   `BRF-XXXXXX-YYYYYY`. O segredo é guardado apenas como hash; o código não é
   registrado em log.
5. O cliente envia o código pelo WhatsApp da contratação. O webhook público
   consome a mensagem antes do fluxo de chat, confere:
   - o `publicRef` da sessão;
   - a validade e o limite de tentativas;
   - o telefone armazenado para o contato da cobrança;
   - o hash do segredo.
6. Somente depois disso é criada uma sessão de navegador. A página e as APIs
   revalidam a sessão e o pagamento em cada requisição.
7. Encaminhar o link para outro navegador exige uma nova prova pelo WhatsApp.
   O segundo navegador não lê respostas, medidas, fotos ou vídeos.

O código expira em 10 minutos por padrão e é revogado ao atingir o limite de
tentativas. Uma nova solicitação revoga os desafios pendentes do mesmo
navegador/cobrança.

## Autorização da arquiteta

A arquiteta usa um cabeçalho `Authorization: Bearer <credencial própria>` nas
rotas `/api/briefing/architect/**`. A credencial é resolvida para um principal
e o briefing só é retornado se `architectId` for exatamente esse principal.

- `urbana.briefing.architect.mode=deny` é o padrão. Nesse modo, toda tentativa
  é negada, inclusive com token válido em outro contexto.
- `local-simulated` existe apenas para demonstração local. Exige
  `default-architect-id` e pelo menos um principal configurado.
- A credencial da arquiteta é um namespace separado. O startup recusa a
  configuração se ela reutilizar `operator.panel.api-token`.
- Não existe provisionamento de identidade de produção aprovado neste ticket.
  SSO/sessão autenticada da arquiteta continua pendente e deve substituir o
  autenticador local antes de qualquer uso real.

Cada leitura de arquivo passa novamente pela identidade e pela associação do
arquivo ao briefing. O cookie do cliente não autoriza as rotas da arquiteta.

## Arquivos privados

- Fotos: JPEG, PNG ou WebP; até 5 fotos, 8 MiB por foto por padrão.
- Vídeo: MP4, QuickTime ou WebM; até 1 vídeo, 50 MiB por padrão, opcional.
- O tipo é detectado pelo conteúdo (magic bytes), não pelo nome nem pelo
  `Content-Type` declarado.
- O nome do arquivo do cliente não é usado no armazenamento nem na resposta.
- A chave de armazenamento é aleatória e fica fora de qualquer diretório
  público. A recuperação é feita por controller autorizado.
- Sem `BRIEFING_STORAGE_DIR`, o upload falha fechado com
  `STORAGE_UNAVAILABLE`; o restante do briefing continua indisponível para
  arquivos.
- Toda resposta de arquivo usa `Cache-Control: no-store`, `nosniff` e CSP
  restritiva.

## Origem do webhook da Meta

Quando a autenticação privada do briefing está habilitada
(`urbana.payments.asaas.enabled=true`), `POST /api/webhook` exige
`X-Hub-Signature-256` calculado com o **Meta App Secret** separado, configurado
em `whatsapp.webhook.app-secret` (`WHATSAPP_APP_SECRET`). O token de challenge
do GET (`whatsapp.webhook.verify-token`) não é aceito como assinatura.

- A validação HMAC-SHA256 usa os bytes brutos exatos do corpo, antes de
  parsing, persistência, mapeamento de endereço ou consumo do código de
  briefing.
- O corpo validado é replicado para o parser JSON; eventos legítimos seguem o
  fluxo normal.
- Assinatura ausente, malformada, incorreta ou calculada sobre outro corpo
  retorna `403` sem efeitos colaterais.
- Se o App Secret estiver vazio, todo `POST /api/webhook` é rejeitado antes de
  qualquer efeito; o challenge GET continua disponível. O modo legado com
  briefing desligado continua aceitando webhook sem assinatura, como antes.
- Segredo, assinatura, corpo, telefone e código nunca são registrados em log.

## Privacidade e IA

- Respostas, medidas, fotos e vídeos nunca são incluídos em prompts, no
  transcript do Hermes ou em chamadas de modelo.
- A mensagem de confirmação (`BRF-...`) é consumida pelo verificador antes de
  chegar ao fluxo conversacional. O teste de integração verifica que o
  `ConversationFlowService` e o gateway de WhatsApp não são chamados.
- Não há envio de e-mail, mensagem ou notificação neste ticket.
- Códigos, tokens de link, telefone completo e cookie não são logados.

## Configuração

Variáveis principais:

| Variável | Padrão | Uso |
| --- | --- | --- |
| `BRIEFING_STORAGE_DIR` | vazio | diretório privado de anexos; vazio desabilita upload |
| `BRIEFING_CHALLENGE_TTL` | `10m` | validade do código |
| `BRIEFING_SESSION_TTL` | `7d` | validade da sessão do navegador |
| `BRIEFING_MAX_ATTEMPTS` | `5` | tentativas por desafio |
| `BRIEFING_COOKIE_SECURE` | `false` | usar `true` com HTTPS |
| `WHATSAPP_APP_SECRET` | vazio | Meta App Secret para `X-Hub-Signature-256`; separado de `WHATSAPP_VERIFY_TOKEN` |
| `BRIEFING_DEFAULT_ARCHITECT_ID` | vazio | principal atribuído ao rascunho |
| `BRIEFING_ARCHITECT_MODE` | `deny` | `deny` ou `local-simulated` |
| `BRIEFING_ARCHITECT_ID` | vazio | id do principal local |
| `BRIEFING_ARCHITECT_TOKEN` | vazio | credencial local da arquiteta |
| `BRIEFING_MAX_PHOTO_BYTES` | `8388608` | limite por foto |
| `BRIEFING_MAX_VIDEO_BYTES` | `52428800` | limite do vídeo |
| `BRIEFING_MAX_DOCUMENT_BYTES` | `20971520` | limite do PDF da ficha oficial |

O controller só é registrado quando `urbana.payments.asaas.enabled=true`, como
no recorte do T01. Nenhum provedor é chamado para abrir, salvar ou recuperar o
briefing.

## Formulários por serviço

O recorte entrega um **formulário provisório de Decor Interiores**, criado
para testar a jornada. Ele não foi copiado de um formulário oficial e não há
validação da arquiteta registrada. No primeiro envio, a implementação exige
largura, comprimento e ao menos uma foto; pé-direito, observações e vídeo
são opcionais.

A [decisão validada pela CEO para o MVP](mvp-decisoes-ceo.md) exige, nos
quatro serviços, fotos e um desenho simples com as medidas no primeiro envio.
O vídeo é aceito e recomendado, mas opcional; a arquiteta pode pedi-lo na
revisão. Reforma inclui tomadas e interruptores; Interiores e Reforma pedem
também medidas e fotos de móveis que serão reaproveitados. Essa decisão ainda
não foi implementada.

Decor Pintura, Decor Fachada e Decor Reforma permanecem sem formulário e falham
fechado (`BriefingFormPolicy.requirementsFor` retorna vazio) até a
implementação. Para os **quatro** serviços, incluindo Interiores, preservar
o fluxo de perguntas, fotos e consentimentos conforme as fontes oficiais e as
[decisões do MVP](mvp-decisoes-ceo.md). Conferir os detalhes que faltam nas
fontes antes de replicá-los; não inventar campos ou obrigatoriedades.

## Fronteiras futuras

- **#71 — cobrança/unidade:** a resolução do link usa
  `BriefingPageService.access(String)` do #71, com `scope=SINGLE_UNIT` ou
  `scope=JOINT_ITEM`, `itemId` e `contractingUnitId`. O rascunho e os anexos são
  chaveados pelo `contractingUnitId`, então dois itens da mesma cobrança
  conjunta não compartilham respostas ou arquivos. O `environmentLabel` do item
  é usado apenas como valor inicial do formulário; a sessão de navegador
  continua vinculada à cobrança e ao contato.
- **#80 — gates de financiamento no chat:** o único ponto compartilhado é
  `BriefingInboundVerifier` no `WebhookController`. Ele consome somente
  mensagens com prefixo `BRF-`; qualquer outra mensagem segue o fluxo atual. O
  ticket #80 deve preservar essa ordem ou substituir o seam por um roteador
  explícito.

## Pendências e riscos conhecidos

- Identidade de produção da arquiteta não foi aprovada/provisionada.
- O Meta App Secret é um segredo operacional ainda não provisionado neste
  ambiente. Quando a autenticação privada do briefing está ligada e ele está
  vazio, o webhook falha fechado; o modo legado sem briefing continua sem
  assinatura por compatibilidade.
- A validação depende de o proxy/ingress preservar os bytes brutos do corpo do
  webhook. Nenhum componente deve reserializar o JSON antes desse filtro.
- O telefone do contato precisa existir em `reception_channel_addresses`. Se
  não existir, a confirmação falha fechada com `VERIFICATION_UNAVAILABLE`.
  O gateway de endereço é registrado mesmo sem o switch do POC Hermes; quando
  o Hermes está ativo, o bean existente é reutilizado.
- Não há antivírus/inspeção profunda de imagem ou vídeo; há limite de tamanho,
  allowlist de tipo por magic bytes e armazenamento privado.
- Limites de quantidade são verificados na aplicação; uploads simultâneos
  podem, em teoria, ultrapassar o limite em uma pequena margem.
- Não há rate limit dedicado para solicitar novos códigos; cada solicitação
  revoga o desafio anterior.
- O armazenamento local não substitui um storage de produção com criptografia,
  backup e expurgo coordenados com o T10.
