# Decisões do MVP — registro da CEO

**Data:** 27/11/2026. **Origem:** respostas ao [guia de decisões](mvp-decisoes-ceo.html). **Status:** decisões de produto registradas; a implementação e a validação operacional pela arquiteta continuam pendentes.

Este registro fecha as escolhas de produto que estavam em aberto. Ele não substitui a validação da arquiteta sobre o que é suficiente para começar cada serviço, a revisão jurídica dos termos e da política, nem o ensaio de aceite em homologação.

## Respostas

| # | Pergunta | Resposta |
| --- | --- | --- |
| 1 | Materiais mínimos de Interiores | **Outra resposta:** fotos e vídeos, além de um desenho simples, podendo ser feito à mão, com as medidas do espaço. Se a cliente quiser aproveitar móveis existentes, também envia medidas e fotos desses móveis. |
| 2 | Materiais mínimos de Pintura | **Outra resposta:** fotos e vídeos, além de um desenho simples, podendo ser feito à mão, com as medidas do espaço. |
| 3 | Materiais mínimos de Fachada | **Outra resposta:** fotos e vídeos, além de um desenho simples, podendo ser feito à mão, com as medidas da fachada ou do muro externo. |
| 4 | Materiais mínimos de Reforma | **Outra resposta:** fotos e vídeos, além de um desenho simples, podendo ser feito à mão, com as medidas do espaço, tomadas e localização dos interruptores. Se a cliente quiser aproveitar móveis existentes, também envia medidas e fotos desses móveis. |
| 5 | Tamanho da ficha | **Trazer todas as perguntas sobre o projeto que já existem.** |
| 6 | Dados para nota fiscal | **Outra resposta:** pedir junto da ficha, em uma parte separada, mas na etapa de pagamento, como em lojas online. |
| 7 | Espaço de criança ou adolescente | **Outra resposta:** perguntar, antes do aceite dos termos gerais, se o espaço será destinado a menor de idade. Se sim, acrescentar ao aceite a opção do Termo de Consentimento Informado para Tratamento de Dados de Crianças e Adolescentes. |
| 8 | Termos da compra | **Revisar um termo por serviço.** |
| 9 | Compra para dois espaços | **Montar uma lista na mesma conversa.** |
| 10 | Avisos no WhatsApp | **Preparar os três avisos da jornada.** |

## O que fica decidido

### Materiais do briefing

**Validado pela CEO:** nos quatro serviços, **fotos e um desenho simples com medidas são obrigatórios no primeiro envio**. O desenho serve como levantamento de medidas e pode ser feito à mão. **Reforma** acrescenta tomadas e localização dos interruptores. Em **Interiores e Reforma**, móveis que a cliente quiser aproveitar entram com medidas e fotos próprias.

Os quatro formulários oficiais contêm o vídeo “Não sabe como fazer o Levantamento de Medidas?”. Ele foi localizado em Interiores, Pintura, Fachada e Reforma; o link do vídeo deve ser preservado ou substituído por instrução equivalente antes de a ficha entrar no produto.

O **vídeo é aceito e recomendado, mas opcional no primeiro envio**. Se precisar dele, a arquiteta pede durante a revisão. Essa decisão se aplica aos quatro serviços e está refletida na [spec #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69).

### Ficha e dados fiscais

Na primeira versão, cada ficha reproduz o **fluxo de perguntas e de envio de fotos do respectivo formulário oficial**: manter ordem, opções, instruções e caminhos condicionais, sem redesenhar a ficha. Conferir no formulário de origem a obrigatoriedade, as validações e os detalhes de anexos que ainda não foram registrados. A regra aprovada para o primeiro envio vale nos quatro serviços: fotos e desenho com medidas são obrigatórios; vídeo é recomendado e opcional.

**Dados fiscais:** depois dos aceites aplicáveis e antes de gerar Pix ou link de cartão, coletar uma vez por pedido, em um único bloco. Usar os campos já presentes nos formulários oficiais: pessoa física informa nome completo e CPF; pessoa jurídica informa razão social e CNPJ; ambas informam e-mail e endereço completo. Só detalhar os componentes do endereço que o emissor exigir. Reutilizar o mesmo tomador na cobrança conjunta. Dados fiscais não passam pela Urba nem pelo briefing; aproveitar o checkout e o cadastro de cliente no Asaas. A emissão fiscal segue o processo atual da Urbana; não incluir emissão automática neste MVP.

### Crianças e adolescentes

Conforme a jornada aprovada, a Urba pergunta **antes do aceite dos termos gerais** se o espaço é destinado a menor de idade. Se sim, apresenta também o **Termo de Consentimento Informado para Tratamento de Dados de Crianças e Adolescentes**. O responsável legal preenche os dados, lê o termo e marca a caixa de concordância, como no formulário atual. Esse aceite é registrado separadamente do aceite dos termos gerais e deve estar concluído antes da cobrança. Não se exige etapa adicional de confirmação no MVP.

- **Guarda:** três meses a partir da data real de entrega registrada pela arquiteta. A regra cobre os dados e materiais de todo o projeto, inclusive os dados do termo, as respostas e os anexos do briefing. Aplicam-se as exceções de guarda já previstas; os registros contratuais e financeiros seguem as regras próprias.
- **Contato oficial para exercer direitos:** `juridico@urbanadobrasil.com` e `(83) 98213-9699`.
- **CPF do responsável:** exibir a máscara `000.000.000-00`, aceitar entrada com ou sem pontuação, validar o CPF e guardar apenas os 11 dígitos. A instrução da tela deve corresponder ao comportamento do campo.

O [formulário extraído](formularios-originais/consentimento-menores/README.md) continua sendo o registro do original. A revisão jurídica do texto atualizado continua como condição para a liberação pública.

### Termos, multiambiente e avisos

- **Termos:** um texto revisado por serviço, cobrindo os quatro serviços, antes de qualquer cobrança.
- **Vários ambientes:** um único pedido em aberto na conversa. A Urba adiciona um par serviço/ambiente por vez e mostra uma lista numerada com preços e total. A cliente pode adicionar, alterar ou remover pelo número; se houver ambiguidade a Urba pede esclarecimento. Ao pedir para pagar, a Urba apresenta o resumo e pede os aceites por item, um de cada vez. Mudança de composição ou preço antes do pagamento exige novo resumo e novos aceites; conservar o histórico. Com todos os aceites atuais e o meio escolhido, usar a cobrança de uma unidade já existente ou a cobrança discriminada do T02 para várias unidades — uma única cobrança ativa para o pedido. Se já houver cobrança pendente, reutilizar o fluxo existente de substituição; pagamento tardio na cobrança substituída segue para revisão humana.
- **Avisos:** preparar os três [textos transacionais definidos no T09](notices-whatsapp-t09.md#textos-definidos-para-o-mvp) — pagamento aprovado, correção solicitada e briefing aprovado. Fora da janela do WhatsApp, cada envio depende de autorização da cliente, modelo aprovado pela Meta e custo validado.

## Ajuste no documento da CEO

O passo “Revisar com a arquiteta” foi reescrito para deixar claro que:

1. a ficha fica salva como **rascunho** e não vai para a arquiteta enquanto a cliente não toca em **Enviar para revisão**;
2. o aviso interno é um **e-mail com link para o painel**, sem respostas, fotos, vídeos ou dados pessoais;
3. a arquiteta **aprova** ou **marca itens específicos** para correção;
4. a cliente vê e corrige **somente os itens marcados**, mantendo o restante salvo;
5. o reenvio volta para **Aguardando revisão**;
6. **não há agendamento antes da aprovação**; em cobrança conjunta, uma unidade aprovada pode avançar enquanto a outra aguarda correção.

## Pendências

### Respostas ao guia complementar — 29/11/2026

1. **Obrigatoriedade:** copiar a regra de cada campo no formulário original, inclusive os que podem ficar em branco. Em Pintura, a nota e o comentário final continuam opcionais. Preservar as condições de cada caminho e a regra de materiais do primeiro envio já aprovada para o MVP.
2. **Imagens de exemplo:** extrair e guardar os arquivos originais dos formulários, mantendo a associação de cada imagem à pergunta ou opção correspondente para reutilizá-la na implementação.
3. **Consentimento para espaços de menores:** a CEO escolheu aguardar para liberar **os formulários ao público** até que o documento atualizado esteja validado. A forma de aceite foi confirmada acima; a equipe pode continuar a implementação e os testes internos.

### Conferências restantes

- Os quatro briefings e o complemento para menores estão nas [extrações dos formulários originais](formularios-originais/README.md). O [registro do termo](formularios-originais/consentimento-menores/README.md#ajustes-aprovados-para-o-mvp) documenta o que precisa ser atualizado em relação ao original.
- Revisar juridicamente os quatro termos, a política de privacidade e o consentimento para menores.
- Validar com dados fictícios no Asaas sandbox o cadastro de tomador usado pela etapa fiscal e pelo checkout.
- Implementar e validar o caminho conversacional multiambiente com a cobrança conjunta do T02.
- Validar aprovação, categoria e custo dos três textos já definidos no T09 antes de habilitar envio pago.
- Restaurar ou recriar a pasta de uploads do formulário de Reforma; a coleta desse formulário está suspensa.
