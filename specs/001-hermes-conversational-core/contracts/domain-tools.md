# Urbana domain tools

O profile Hermes expõe exclusivamente as ferramentas abaixo. Os nomes registrados podem receber o prefixo do plugin, mas seu significado é estável.

## Binding and authentication

- O modelo não informa telefone nem `contactId`.
- O plugin inclui somente o `sessionId` obtido do runtime e sua identidade técnica.
- A Urbana Connect exige um lease de turno ativo e resolve sessão, turno, mensagem e contato canônicos.
- Chamadas usam token interno distinto de `API_SERVER_KEY`.
- Mutações usam `idempotencyKey` derivada exclusivamente pelo backend; o modelo não fornece nem sobrescreve a chave.

## `get_customer_profile`

Leitura dos fatos confirmados e tentativos permitidos para o contato da sessão.

Output inclui somente `facts`, `missingIcpFields` e `previousServices`. Não retorna telefone, transcript integral ou dados de outro contato.

## `update_customer_fact`

Input: `factType`, `value`, `evidence`, `confidence`.

Regras:

- `CONFIRMED` exige declaração explícita identificável no turno atual;
- inferência é gravada como `TENTATIVE`;
- correção cria nova versão e supersede a anterior;
- tipos fora da allowlist são rejeitados.

## `list_available_services`

Retorna catálogo sintético aprovado: tipo, descrição, escopo e preço. Não retorna links reais de cobrança nesta POC.

## `prepare_terms`

Input: `serviceType`.

Exige serviço válido e ICP completo. Retorna texto/link fixture dos termos e registra `PRESENTED` somente quando a operação for aceita.

## `open_minor_consent`

Sem argumentos de negócio. Abre ou reemite o link privado do Termo de
Consentimento Informado para o responsável legal da unidade já vinculada à
conversa. Use antes de `prepare_terms` quando o espaço for destinado a uma
pessoa menor de idade. Retorna `status`, `pageUrl` e a orientação ao cliente;
não registra aceite nem cria cobrança. O aceite só é válido para a revisão do
pedido informada pelo backend e é verificado novamente pelo gate antes do
pagamento.

## `prepare_payment`

Input: `serviceType`, `method`.

Exige ICP completo, serviço confirmado e termos aceitos. Retorna instrução fixture não transacional.

## `get_open_order`

Leitura do pedido em aberto durável da conversa. Retorna `items` numerados com
`serviceType`, `serviceName`, `environment`, `price`, `accepted`,
`termsPresentationId` e `acceptedAt`, além de `summary`, `total`, `allAccepted`,
`nextAcceptanceItemNumber` e `revision`. Não cria cobrança e não altera aceite.

## `add_order_item`

Input: `serviceType`, `environment`, `orderIntent` opcional (`ADD_TO_OPEN_ORDER`
ou `NEW_CONTRACT`).

Exige que o serviço exista no catálogo aprovado e que o ambiente seja
suportado por mensagem do turno atual. Em um pedido em aberto ainda não pago,
cria uma nova revisão e invalida todos os aceites anteriores. Se o pedido atual
já foi pago, ou se a pessoa pediu uma contratação separada, abre um novo pedido
na mesma conversa preservando o anterior; o novo pedido exige resumo, termos,
avisos e cobrança próprios. Com outro pedido em aberto, `NEW_CONTRACT` é
recusado com explicação e sem nova cobrança. Retorna a lista numerada, o total e
`newPurchase`.

## `change_order_item`

Input: `itemNumber`, `serviceType` opcional, `environment` opcional.

Pelo menos um campo de alteração é obrigatório. O número é o da lista atual.
A alteração preserva o identificador do item, recalcula o preço de catálogo,
invalida todos os aceites e devolve um novo resumo. Número ausente ou
ambíguo recebe pergunta de esclarecimento.

## `remove_order_item`

Input: `itemNumber`.

Remove o item, renumera a lista, invalida os aceites restantes e devolve o novo
resumo.

## `prepare_order_payment`

Input: `method` (`PIX` ou `CARD`).

Exige todos os itens com aceite atual. Se faltar aceite, retorna
`ACCEPTANCE_REQUIRED` com `itemNumber`, `termsUrl` e o resumo; não cria
cobrança. Com um item, usa a cobrança unitária existente; com dois ou mais,
usa a cobrança conjunta discriminada. Mantém uma única cobrança ativa,
substitui a anterior quando a composição, o preço ou o método mudam e devolve
`mode`, `status`, `nextAction`, `paymentMode`, valores e links.

## `request_human_handoff`

Input: `reason`.

Muda a conversa para `HUMAN`. Após sucesso, nenhuma outra ferramenta ou resposta automática pode ser publicada para o contato naquele turno, exceto a confirmação determinística de transferência validada pela Urbana Connect.

## Backend-only operations

As operações abaixo não são ferramentas do modelo:

- aprovar ou rejeitar comprovante;
- liberar briefing;
- unir contatos;
- enviar mensagem no WhatsApp;
- alterar catálogo, preço, desconto, prazo ou disponibilidade.
