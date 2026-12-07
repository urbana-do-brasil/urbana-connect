# Consentimento para espaços de menores — MVP #69

**Estado:** implementação local do backend, da página privada, do gate de
cobrança. A liberação ao público continua bloqueada pela revisão jurídica do
termo. O checkout consulta o gate quando existe pedido de consentimento para a unidade; o ponto de integração
para o agente de pagamento está descrito abaixo.

## Regra entregue

- O responsável legal recebe um link privado e opaco, lê o termo atualizado e
  registra o aceite **separado** do aceite dos termos gerais.
- O registro guarda a unidade de contratação, a revisão do pedido, a revisão da
  própria solicitação, a versão e o hash SHA-256 do termo lido.
- O CPF aceita entrada com ou sem pontuação, é validado pelos dígitos
  verificadores e é persistido **somente com os 11 dígitos**. A página e as
  respostas nunca exibem o número completo; a confirmação mostra
  `***.***.***-XX`.
- Os contatos oficiais `juridico@urbanadobrasil.com` e `(83) 98213-9699`
  aparecem no termo, na página e na resposta de estado.
- O prazo do termo é de **três meses** contados da data real de entrega
  registrada pela arquiteta. A redação preserva as cinco cláusulas do
  formulário original e remove os marcadores de contato.
- Um tombstone de expurgo (`DISPOSING` ou `DISPOSED`) bloqueia a abertura, a
  leitura, o aceite e o gate de cobrança daquela unidade.
- O token bruto do link só existe na resposta interna que o cria. O Mongo
  guarda apenas o hash SHA-256. O link expira em 72 horas por padrão e pode ser
  reemitido, o que incrementa `requestRevision` e invalida o token anterior.
- Há no máximo uma solicitação por `contractingUnitId + orderRevision` e um
  aceite por `contractingUnitId + orderRevision`, garantidos por índices únicos.

## Superfície HTTP

| Método | Caminho | Uso |
| --- | --- | --- |
| `POST` | `/internal/minors-consent/requests` | Emite ou reemite o link privado para uma conversa/unidade/revisão. Exige bearer próprio. |
| `GET` | `/consentimento-menores/{token}` | Página privada com o termo renderizado no servidor e o formulário do responsável. |
| `GET` | `/consentimento-menores/{token}/api/state` | Estado do link, termo, versão/hash, contatos e aceite mascarado. |
| `POST` | `/consentimento-menores/{token}/api/acceptance` | Registra o aceite separado. |

A emissão interna recebe:

```json
{
  "contactId": "contact-123",
  "conversationId": "conversation-456",
  "orderRevision": 7
}
```

O endpoint confere se a conversa pertence ao contato e recusa a emissão
quando a unidade está expurgada. Em um pedido com um item, o próprio pedido
identifica a unidade, o serviço e o ambiente. Com vários itens, a unidade
precisa estar identificada na conversa. Para conversas sem pedido, esses
dados vêm da conversa.

Quando há pedido, `orderRevision` deve corresponder à revisão armazenada. Se
a revisão mudar, um link pendente deixa de abrir o formulário e de receber
aceite. Os registros de aceite anteriores continuam vinculados à revisão em
que foram feitos.

O aceite recebe os dados do responsável e da criança, a declaração marcada e
`termsVersion`/`termsHash`. Hash divergente, CPF inválido, criança com 18 anos
ou mais, declaração ausente ou link expirado não criam registro.

## Persistência

Coleções aditivas no Mongo existente:

| Coleção | Conteúdo |
| --- | --- |
| `minor_consent_requests` | Token hash, unidade, revisão do pedido, snapshot do termo, estado, expiração e revisão da solicitação. |
| `minor_consent_acceptances` | Evidência imutável do aceite, com CPF em 11 dígitos, versão/hash do termo, unidade e revisão do pedido. |

Nenhum dado do consentimento é gravado no transcript do Hermes nem enviado a
um modelo. Não há chamada a WhatsApp, SMTP, Asaas ou qualquer provedor nesta
entrega.

## Integração com o checkout

O gate reutilizável está exposto como o bean
`br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate`.
`FiscalDataService.requireReady(...)` consulta o pedido de consentimento mais
recente da unidade antes de liberar a cobrança. Se existir pedido, o aceite
precisa estar vigente; `REQUIRED`, `STALE_REVISION`, `TERMS_STALE` e `PURGED`
bloqueiam o pagamento. A conversa multiambiente reutiliza o mesmo gate por
unidade.

O fluxo conversacional abre o pedido com `open_minor_consent` antes dos termos.
A resposta “espaço para menor” é registrada por esse pedido; não é inferida do
texto. A conversa recebe também um código de confirmação de seis dígitos,
entregue em mensagem separada e exigido na página; o link sozinho não conclui o
aceite. O CPF completo e o token do link não entram em logs ou mensagens.

## Testes

```bash
cd apps/urbana-connect-api
JAVA_HOME=$HOME/.sdkman/candidates/java/21.0.12-tem \
  ./gradlew test --tests 'br.com.urbana.connect.domain.minorsconsent.model.CpfTest' \
  --tests 'br.com.urbana.connect.application.minorsconsent.*' --no-daemon
```

Os testes cobrem CPF, hash/versão do termo, gate, página privada, aceite
separado, persistência apenas dos 11 dígitos, expiração/reemissão, revisão do
pedido e tombstone de expurgo. A suíte completa do backend também é executada
sem alterar os testes existentes.

## Lacunas e riscos conhecidos

- **Revisão jurídica:** o texto é uma versão de teste (`2026-11-29-mvp-draft`);
  a liberação pública continua condicionada à validação do documento.
- **Segundo fator:** o link é privado por token de 256 bits, mas não exige a
  prova pelo WhatsApp usada no briefing. Um link encaminhado permite leitura e
  aceite. Antes de produção, avaliar o mesmo desafio de navegador/WhatsApp ou
  outra prova de posse do responsável.
- **Marcador de menor no pedido:** o pedido de consentimento é o marcador
  durável. O fluxo conversacional precisa abri-lo antes dos termos; não inferir
  a resposta do texto.
- **Retirada do consentimento:** o termo prevê o direito de retirada, mas o MVP
  ainda não tem fluxo de revogação. O aceite é evidência contratual e não é
  apagado pelo expurgo do briefing.
- **Criptografia em repouso:** os dados do responsável e da criança usam o Mongo
  existente. Não há criptografia de campo específica neste recorte.
- **Rate limit e CSRF:** não há limite dedicado de tentativas no formulário; o
  token é aleatório e expira, mas o POST não usa um token CSRF adicional.
- **Multiambiente:** a chave é sempre a unidade. A cobrança conjunta deve chamar
  o gate item a item; a conversa multiambiente reutiliza o mesmo gate fiscal.
