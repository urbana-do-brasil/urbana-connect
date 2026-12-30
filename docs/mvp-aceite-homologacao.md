# MVP 1.0 — roteiro de aceite em homologação

**Status:** roteiro preparado; aceite **não executado**. [Spec #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69) · [Aceite #81](https://github.com/urbana-do-brasil/urbana-connect/issues/81).

Testes locais com simuladores não comprovam a operação em homologação. Usar apenas contatos, ambientes, arquivos e cobranças fictícios. Não usar dinheiro real, dados de clientes, contatos não autorizados ou credenciais de produção. O parecer da CEO é registrado após executar a jornada; não é substituído por testes automatizados nem autoriza promoção.

## Pré-requisitos

| Responsável | Confirmar antes do ensaio |
| --- | --- |
| Equipe técnica | Registrar o SHA em homologação, concluir a revisão da entrega e verificar que os recursos pagos e destrutivos continuam desativados até autorização específica. Se testar o envio de avisos, confirmar que há apenas uma instância fazendo o disparo, conforme a limitação atual. |
| Responsável pelo projeto | Disponibilizar Asaas sandbox e contatos de teste autorizados no WhatsApp; confirmar em sandbox os retornos de Pix e cartão, as versões de termos de teste e os estados de cobrança. Usar aceite individual até validação jurídica do conjunto. |
| Equipe técnica e arquiteta | Confirmar o acesso individual da arquiteta, o armazenamento privado isolado e o ingresso assinado pela Meta no ambiente de teste. Credenciais simuladas não servem como evidência de autorização real. |
| Arquiteta | Conferir materiais mínimos de cada Decor, uma agenda de teste autorizada e uma caixa de e-mail interna de teste. |
| Responsável e CEO | Para avisos fora da janela, verificar a categoria, aprovação e custo dos modelos. Não habilitar disparo pago sem autorização separada; registrar como pendente se não for validado. |

## Jornada principal

A jornada de briefing e revisão usa as quatro fichas oficiais extraídas, com
[decisões de produto](mvp-decisoes-ceo.md) registradas. A implementação local
está habilitada para Interiores, Pintura, Fachada e Reforma; a validação
operacional pela arquiteta e o ensaio em homologação continuam pendentes.

Quando os formulários forem aprovados, repetir a jornada com os quatro serviços.
Distribuir Pix e cartão à vista entre os ensaios, cobrindo os dois meios no
sandbox.

1. Iniciar a conversa, identificar serviço e ambiente e conferir o resumo e o aceite dos termos. Registrar a escolha sobre os avisos separadamente; recusar não impede a compra. Em um ensaio com espaço destinado a menor, verificar que o aceite separado do responsável, com termo de teste, precede a cobrança. Preencher dados fiscais fictícios uma vez por pedido na etapa de pagamento.
2. Confirmar que o briefing está bloqueado enquanto o pagamento estiver pendente. Após a aprovação integral da cobrança correta no Asaas sandbox, verificar que a unidade certa pode avançar.
3. No celular, confirmar o acesso pelo WhatsApp, salvar o rascunho, reabrir o link, recuperar o conteúdo e enviar para revisão. A arquiteta confere a fila e o aviso por e-mail sem dados do cliente ou anexos.
4. Em pelo menos um caso, apontar uma correção, reenviar só o item solicitado e confirmar que não há agendamento antes de nova aprovação.
5. Após aprovação, receber o link e reservar um horário. Verificar que a **reserva efetiva** aparece no Google Agenda e que a confirmação esperada vem do Google, sem sincronização ou confirmação duplicada da Urba. O envio do link, isoladamente, não comprova a reserva.

## Exceções essenciais

| Cenário | Evidência esperada |
| --- | --- |
| Cobrança pendente, rejeitada ou divergente | Nenhuma liberação do briefing. A equipe verifica também eventos duplicados e pagamento por cobrança substituída, sem estorno automático. |
| Duas unidades em cobrança conjunta | Pela conversa, montar a lista, conferir o total e aceitar cada unidade. Alterar a lista invalida os aceites anteriores. Conferir o pagamento discriminado e que uma unidade aprovada pode avançar enquanto a outra aguarda correção. Um teste isolado da API do T02 só comprova a operação de cobrança. |
| Consentimento para espaço destinado a menor | Usar apenas dados fictícios. Sem o aceite do responsável, não emitir cobrança. Confirmar que os dados ficam fora do histórico da Urba e que o expurgo do projeto os remove no prazo aplicável. |
| Acesso privado | Um link encaminhado não dá acesso ao conteúdo. Uma identidade não autorizada não consulta briefing ou anexos. Usar apenas as contas e os arquivos fictícios preparados para o ensaio. |
| Atendimento humano | A arquiteta assume, lê o histórico e responde na mesma conversa; a Urba fica em silêncio. Após devolução explícita, no máximo uma mensagem pertinente, sem replay. |
| Avisos operacionais | Conferir os três avisos e a unidade correta com transporte simulado. Fora da janela, sem autorização ou modelo aprovado e habilitado, nenhum texto livre é enviado. Não habilitar modelos pagos neste ensaio. |
| Falta de saldo e recarga simuladas | Avisos internos de saldo baixo/esgotado, fila humana sem resposta automática e preservação do histórico. A recarga não reassume conversas encaminhadas. |
| Fim do suporte ou cancelamento definitivo, com dados descartáveis | Conteúdo expurgado, termos e pagamentos preservados. Evidência de restauração é separada e só pode usar cópias de teste isoladas. |

## Registro do parecer

Para cada cenário, anotar SHA, data, serviço, meio de pagamento, resultado observado, evidência sanitizada, pendência e responsável. Marcar **passou**, **falhou** ou **não executado**. Não registrar links de acesso ao briefing, tokens, contatos, anexos ou dados do cliente como evidência.

**Parecer da CEO:** pendente. **Homologação:** não executada. **Lançamento:** não autorizado por este documento.

## Primeira mensagem e vínculo de sessão (#115)

1. Usar um contato fictício inédito e outro sem vínculo ativo no MongoDB, com uma sessão antiga de mesmo título no Hermes. Preparar essa condição apenas com dados isolados. Não apagar históricos nem reativar vínculos por título. Registrar antes do teste, em modo somente leitura, os identificadores e o tamanho do histórico dos contatos vizinhos; nenhuma sessão ou vínculo de outro contato pode ser alterado ou removido.
2. Conferir o vínculo ativo pelo identificador de sessão em ambos os sistemas. Se estiver ausente, a primeira mensagem deve criar uma sessão nova. O histórico antigo fica separado e intacto. Verificar que a criação de sessão não envia título herdado nem reaproveita sessão antiga por título.
3. Consistência Hermes ↔ MongoDB, sempre por leitura e sem limpeza destrutiva:
   - no MongoDB, ler o documento de `reception_agent_session_links` cujo `_id` é o contato fictício e anotar `hermesSessionId`, `status` e `lineage`;
   - no Hermes, consultar `GET /api/sessions/{hermesSessionId}` e `GET /api/sessions/{hermesSessionId}/messages` com o identificador ativo anotado;
   - confirmar que o identificador ativo existe no Hermes, que o histórico dessa sessão pertence apenas ao contato de teste e que a sessão antiga de mesmo título continua existindo com o histórico original, sem ter sido apagada ou misturada;
   - repetir a leitura dos contatos vizinhos e confirmar que seus documentos, sessões e históricos permanecem inalterados. Não usar exclusão em massa, limpeza por título ou remoção de sessões alheias como preparação ou evidência.
4. Entregar simultaneamente duas cópias do mesmo evento. Confirmar um vínculo ativo, uma execução da primeira pergunta e uma resposta. Conferir que o segundo contato não recebeu conteúdo do primeiro e repetir a checagem de consistência do passo 3.
5. Simular recusa de conexão e depois indisponibilidade persistente. Verificar uma única nova tentativa segura e, em caso de falha, orientação para reenviar a pergunta. Se houver dúvida sobre o envio do chat, conferir reconciliação sem novo disparo e com o turno apontando para a sessão ativa substituída. Repetir com atendimento humano assumido durante a criação ou recuperação e verificar silêncio da Urba, sem sessão nem mensagem automática nova para o cliente.
