# POC Manual Chat

Aplicação React/Vite para testar manualmente o fluxo conversacional local da
Urbana Connect. O chat usa somente a API HTTP pública da aplicação Urbana;
não acessa MongoDB ou Hermes diretamente.

## Desenvolvimento

Requer Node.js 24 LTS.

```bash
cd apps/poc-chat
npm ci
npm run test -- --run
npm run typecheck
npm run lint
npm run build
```

Para executar a aplicação localmente:

```bash
npm run dev
```

Os testes rápidos ficam em `src/` e os cenários Playwright em `e2e/`:

```bash
npm run test:e2e
```

O cenário `briefing.spec.ts` usa um servidor local de fixtures para servir o
HTML/CSS/JS reais do briefing privado em `/briefing-assets` e simula as APIs.
Ele valida o layout móvel, o rascunho retomado pelo mesmo link, o envio
deliberado para revisão, o bloqueio por material obrigatório ausente, o estado
de link encaminhado sem formulário e a correção somente dos itens liberados
pela arquiteta, incluindo vídeo quando pedido e a substituição de um arquivo
específico mesmo com a cota cheia. A autorização real de pagamento, WhatsApp,
sessão, e-mail e arquivos é coberta pelos testes de integração da API.

## Painel da arquiteta

O painel autorizado fica em `/painel`. Ele lista **Aguardando atendimento
humano**, mostra o histórico canônico, permite assumir a conversa, responder
pelo mesmo destinatário do WhatsApp e devolver a conversa à Urba.

O acesso exige um token configurado no backend. No stack local, defina
`OPERATOR_PANEL_ENABLED=true` e `OPERATOR_PANEL_API_TOKEN=<valor aleatório>`
em `.env.poc` (veja `.env.poc.example`). Sem os dois, a API do painel não é
exposta. O token não é embutido no bundle; ele é informado na tela de acesso e
mantido apenas em `sessionStorage`. A identidade individual de produção (SSO ou
sessão autenticada) ainda é um item de provisionamento operacional.

Respostas humanas e a mensagem proativa de devolução só saem com a janela de
atendimento do WhatsApp aberta, calculada pelo relógio do servidor a partir da
última mensagem real do cliente naquela conversa. Fora da janela, o painel
informa que ela expirou e não envia texto; o modelo aprovado para esse caso
continua no escopo do T09. Contatos sintéticos `poc:` continuam demonstráveis,
mas são registrados apenas no transcript local.

## Revisão de briefings

A revisão das unidades enviadas fica em `/painel/revisao`. A arquiteta entra com
a credencial própria configurada no backend (`BRIEFING_ARCHITECT_MODE` e
`BRIEFING_ARCHITECT_TOKEN`, nunca o token do painel de atendimento), vê a fila
**Aguardando revisão**, abre a unidade indicada pelo link interno do e-mail sem
dados do cliente e aprova ou registra os itens pendentes. Ao registrar
pendências, a arquiteta marca quais campos o cliente pode corrigir; o restante
do briefing e os arquivos já enviados permanecem bloqueados. O cliente reenvia
apenas essa correção e a unidade volta para a fila. A orientação ao cliente é
registrada por um simulador local (`BRIEFING_CORRECTION_NOTIFICATIONS_MODE`);
este painel não envia WhatsApp nem template pago.

O link privado do e-mail é montado a partir de `BRIEFING_REVIEW_BASE_URL` e
aponta para `/painel/revisao?briefingId=...`. Ele não carrega credencial,
telefone, respostas, medidas ou anexos. O Nginx encaminha apenas
`/api/briefing/architect/` com o cabeçalho da arquiteta e sem cookies do
cliente. O cenário `architect-review.spec.ts` cobre a fila, a leitura dos
materiais, a aprovação, as pendências e a recusa de credencial inválida.

## Container

O contrato estático do container pode ser verificado com:

```bash
./container.test.sh
```

As verificações live dependem do stack local e de um `.env.poc` configurado na
raiz do repositório. Tokens permanecem no ambiente do runtime e não devem ser
expostos no navegador, em logs ou neste README.
