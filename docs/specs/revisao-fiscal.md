# Revisão de cadastro no Asaas (#111)

Quando o Asaas exige revisão, o perfil fiscal do pedido fica pendente. O financeiro identifica o cadastro correto no Asaas e confirma o vínculo pela API interna. A Urba preserva o pedido, o histórico e o link até sua expiração. A revisão não altera dados no Asaas, não cria cobranças e não implica aceite de termos.

## Operação

Habilitar a recepção Hermes (canal oficial com `HERMES_CHANNEL_ENABLED=true` sem simulador, ou o modo POC existente) e o Asaas (`ASAAS_ENABLED=true`). A revisão fiscal depende da recepção e do Asaas, nunca do simulador isoladamente; em homologação compartilhada use o canal oficial com `HERMES_POC_ENABLED=false`, conforme [hermes-channel.md](../hermes-channel.md). Provisionar URBANA_FINANCE_TOKEN apenas na API e entregar a credencial exclusiva ao financeiro por cofre. Valor vazio bloqueia o acesso com 403. Não reutilizar credenciais do painel ou da POC. Manter o caminho interno fora do ingresso público e usar canal protegido. O painel atual não possui permissão financeira.

Com Authorization Bearer, usar a base /internal/finance/fiscal-reviews.

1. GET na base lista o identificador de perfil e o documento mascarado.
2. GET /{profileId} lista os identificadores de cliente com o mesmo documento. Conferir o histórico no Asaas antes de selecionar. Se não houver candidato ou a consulta estiver incompleta, tratar a divergência no provedor antes de repetir. Não unir ou excluir registros.
3. POST /{profileId} com JSON {"customerId":"cus_exemplo"} confere novamente o documento, a conversa atual e os termos. Só a primeira liberação vence. Conflito retorna 409, indisponibilidade do provedor retorna 503.
4. Conferir notification na resposta. SENT indica envio ao canal, SIMULATED registra o aviso no simulador. WINDOW_CLOSED, NO_ADDRESS ou DELIVERY_UNCERTAIN exigem acompanhamento manual. A liberação já foi gravada. Verificar o histórico antes de orientar o cliente no próximo contato. Não repetir o POST para reenviar.

## Aceite e limites

- Na janela de 24 horas da última mensagem recebida, a Urba avisa o cliente pelo WhatsApp para retomar o mesmo pedido. Não envia identificadores fiscais. Fora da janela, não dispara mensagem livre.
- O cliente pode reenviar os mesmos dados no link pendente ou solicitar novo link se expirado. O fluxo normal volta a conferir o pedido antes da cobrança.
- O vínculo e o instante da revisão ficam no perfil. A credencial é da equipe, sem autoria individual. Uma interrupção entre a gravação e o envio requer conciliação manual. A fila inclui revisões sinalizadas a partir desta versão. Para pendência anterior, repetir o envio fiscal e verificar a fila.
