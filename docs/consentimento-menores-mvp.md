# Consentimento para espaços de menores — MVP #69

**Estado:** implementação local do backend, da página privada e do gate de
cobrança. A liberação ao público continua bloqueada pela revisão jurídica do
termo. O checkout **não foi alterado** nesta entrega; o ponto de integração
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

O endpoint confere se a conversa pertence ao contato, se ela já tem unidade,
serviço e ambiente, e recusa a emissão quando a unidade está expurgada. O
`orderRevision` é a revisão do pedido usada pelo checkout; ele não é inferido
da versão da conversa, porque a apresentação e o aceite dos termos gerais
avançam essa versão depois do consentimento.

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

## Ponto de integração do checkout (não editado)

O gate reutilizável está exposto como o bean
`br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentGate`:

```java
MinorConsentDecision decision = minorConsentGate.requireAccepted(
        conversation.contractingUnitId(), orderRevision);
```

O agente de pagamento deve:

1. manter no pedido a resposta durável de que o espaço é destinado a menor e a
   revisão do pedido usada para montar o resumo;
2. chamar o gate **antes** de criar qualquer cobrança no provedor, tanto em
   `PixCheckoutService.requireCurrentTerms(...)`/criação da cobrança de uma
   unidade quanto em `JointChargeService` para cada item de uma cobrança
   conjunta;
3. passar exatamente a unidade e a revisão do pedido que serão cobradas; não
   substituir a revisão pela versão atual da conversa;
4. tratar `REQUIRED`, `STALE_REVISION`, `TERMS_STALE` e `PURGED` como bloqueio
   total, sem chamada ao Asaas e sem criar cobrança parcial;
5. não registrar o CPF completo nem o token do link em logs ou mensagens.

Enquanto o marcador de “espaço para menor” não existir no pedido, o checkout
continua sem chamar o gate. Esse é o principal item de integração pendente e
deve falhar fechado quando a resposta for desconhecida.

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
- **Marcador de menor no pedido:** não implementado neste recorte; sem ele o
  checkout não sabe quando chamar o gate. A integração deve ser feita pelo
  agente de pagamento com uma resposta durável, nunca inferida do texto.
- **Retirada do consentimento:** o termo prevê o direito de retirada, mas o MVP
  ainda não tem fluxo de revogação. O aceite é evidência contratual e não é
  apagado pelo expurgo do briefing.
- **Criptografia em repouso:** os dados do responsável e da criança usam o Mongo
  existente. Não há criptografia de campo específica neste recorte.
- **Rate limit e CSRF:** não há limite dedicado de tentativas no formulário; o
  token é aleatório e expira, mas o POST não usa um token CSRF adicional.
- **Multiambiente:** a chave é sempre a unidade. A cobrança conjunta deve chamar
  o gate item a item; este recorte não altera a conversa multiambiente.
