# Briefing oficial — Decor Pintura

Para reproduzir a ficha, use a [extração visual de Pintura](formularios-originais/pintura/README.md), com as configurações da prévia e as imagens originais.

Referência para a [issue #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69). Levantamento de 27/11/2026 na edição de **Briefing Decor Pintura**, com o título exibido ao participante **Decor Pintura**. [Formulário de origem](https://forms.gle/6FWqQCxmUxVKc6xG7). Foram conferidas as sete seções e as 27 perguntas configuradas, sem consultar respostas. As regras abaixo descrevem o formulário existente.

**Decisão validada pela CEO:** no MVP, o primeiro envio exige fotos e um desenho simples com as medidas do espaço, que pode ser feito à mão. O vídeo é aceito e recomendado, mas opcional; a arquiteta pode pedi-lo na revisão. O formulário oficial tem um vídeo de orientação e um upload que aceita PDF, imagem e vídeo sem exigir um arquivo de cada tipo. Ver [decisões da CEO](mvp-decisoes-ceo.md).

## 1. Decor Pintura

> Na Urbana do Brasil, sua privacidade é importante para nós. Este formulário e nossa Política de Privacidade cumprem a Lei Geral de Proteção de Dados.
>
> Este Briefing tem a finalidade de coletar suas preferências de estilo, necessidade e orçamento para elaboração de consultoria de decoração de espaço.

O Google Forms coleta automaticamente o e-mail dos participantes. Na prévia, o campo de e-mail aparece como obrigatório, além dos campos de e-mail nas seções fiscais.

| Pergunta | Tipo | Obrigatória | Opções e regras |
| --- | --- | --- | --- |
| Conheça nosso Termo de Adesão Decor Pintura e Política de Privacidade. | Caixas de seleção | Sim | Exatamente uma opção: “Confirmo ter lido e compreendido o Termo de Adesão e Política de Privacidade e concordo com todos os seus termos e condições.” |
| O serviço é para Pessoa Física ou Jurídica? | Múltipla escolha | Sim | **Pessoa Física** → seção 3; **Pessoa Jurídica** → seção 2. |

## 2. Dados da Empresa

“Iremos precisar de alguns dados para emissão da Nota Fiscal.” Após esta seção, ir para a seção 5.

| Pergunta | Tipo | Obrigatória | Opções e regras |
| --- | --- | --- | --- |
| Nome da Empresa | Resposta curta | Sim | |
| CNPJ | Resposta curta | Sim | Descrição: `00.000.000/0001-00`. Validação: expressão regular, “Contém”, `(^\d{2}\x2E\d{3}\x2E\d{3}\x2F\d{4}\x2D\d{2}$)`. Erro: “Informe um CNPJ válido”. |
| E-mail | Resposta curta | Sim | Validação: expressão regular, “Contém”, `[a-zA-Z0-9_.+-]+@[a-zA-Z0-9-]+.[a-zA-Z0-9-.]+`. Erro: “Informe um e-mail válido”. |
| Endereço Completo | Parágrafo | Sim | A descrição dá um exemplo com logradouro, número, bairro, cidade e CEP. |

## 3. Vamos nos conhecer melhor

“Temos duas perguntinhas só pra gente se conhecer melhor.” Há três perguntas. Após esta seção, ir para a seção 4.

| Pergunta | Tipo | Obrigatória | Opções |
| --- | --- | --- | --- |
| Como você prefere que a nossa equipe se refira a você? | Múltipla escolha | Sim | Ela / Dela (Feminino); Ele / Dele (Masculino); Elu / Delu (Neutro); Prefiro não responder. |
| Conta pra gente: é a sua primeira vez contratando arquiteto/design? | Múltipla escolha | Sim | Sim, é a minha primeira vez! (Não entendo muito do processo ainda); Não, já contratei antes e já conheço um pouco de como funciona. |
| Qual é a sua ocupação? | Múltipla escolha | Sim | Microempreendor; Assalariado; Outro. |

## 4. Dados Pessoais

“Iremos precisar de alguns dados para emissão da Nota Fiscal.” Após esta seção, ir para a seção 5.

| Pergunta | Tipo | Obrigatória | Opções e regras |
| --- | --- | --- | --- |
| Nome Completo | Parágrafo | Sim | |
| CPF | Resposta curta | Sim | Validação: expressão regular, “Correspondências”, `^([0-9]){3}\.([0-9]){3}\.([0-9]){3}-([0-9]){2}$`. Erro: “O CPF informado deve ser 000.000.000-00”. |
| E-mail | Resposta curta | Sim | Mesma validação e mensagem de erro da seção 2. |
| Endereço Completo | Parágrafo | Sim | A descrição dá um exemplo com logradouro, número, bairro, cidade e CEP. |

## 5. Conheçendo o Espaço

“Nos conta melhor como é o espaço e suas necessidades.” Após esta seção, ir para a seção 6.

| Pergunta | Tipo | Obrigatória | Opções e regras |
| --- | --- | --- | --- |
| Como você usa ou quer utilizar esse espaço? | Parágrafo | Sim | |
| O que você imagina para esse espaço? | Parágrafo | Sim | |
| Quanto quer gastar para transformá-lo? | Parágrafo | Sim | |
| Se você já tem ideias ou preferências, insira aqui algumas delas. | Upload | Não | “Insira imagens ou vídeos curtos”. Aceita imagem ou vídeo; até 10 arquivos, 100 MB por arquivo. |
| Insira o levantamento de medidas, imagens e vídeos curtos do espaço. | Upload | Sim | Aceita PDF, imagem ou vídeo; até 10 arquivos, 100 MB por arquivo. Instrução: desenhar a planta em vista superior com todas as medidas; em caso de dúvida, entrar em contato pelo WhatsApp. |

Entre os dois uploads, há um vídeo instrutivo com o título “Não sabe como fazer o Levantamento de Medidas?” e o link “Veja o vídeo direto no Youtube”. O editor informa um limite total de arquivos de 100 GB no formulário. O upload obrigatório agrupa os materiais: a configuração observada não exige separadamente um arquivo de cada tipo nem torna o vídeo obrigatório por si só.

## 6. Conheçendo o estilo

“Vamos conheçer suas preferências, sinta-se a vontade para marcar mais de uma opção.” Após esta seção, ir para a seção 7.

| Pergunta | Tipo | Obrigatória | Opções |
| --- | --- | --- | --- |
| Você irá fazer você mesmo ou vai contratar um pintor? | Múltipla escolha | Sim | Irei colocar a mão na massa; Irei chamar um pintor. |
| Você está disposto a investir um pouco mais para ter uma pintura artística? | Múltipla escolha | Sim | Sim, gostaria nesse momento; Não, nesse momento quero algo mais básico. |
| Quais combinações mais lhe agrada? | Caixas de seleção | Sim | Claro; Escuro; Contrastante; Monocromático; Tons Pastel; Vibrante. |
| Quais padrões mais lhe agradam? | Caixas de seleção | Sim | Liso; Listras; Geométrico; Setorizado Geométrico; Setorizado Geométrico Orgânico; Meia parede; Flores; Flores e Folhas; Flores e Formas; Folhas e Formas; Formas Orgânicas; Tipografia Cursiva; Tipografia Mesclada; Tipografia com formas. |
| Quais cores lhe agradam? | Caixas de seleção | Sim | Cores primárias (azul, vermelho e amarelo); Cores secundárias (violeta, verde e laranja); Cores terciárias e intermediárias (verde limão, azul turquesa, púrpura, abóbora, ocre, amarelo limão, etc.); Cores neutras (branco, preto, cinza e marrom); Cores quentes (amarelo limão, amarelo, laranja, ocre, vermelho); Cores frias (verde, azul turquesa, azul, violeta, púrpura, rosa). |
| Quais cores você NÃO gostaria para esse espaço? | Resposta curta | Sim | |
| Você está disposto a gastar um pouco mais por esses efeitos? | Caixas de seleção | Sim | Cimento Queimado; Cimento Queimado Colorido; Marmorizado; Não. |

Há imagens ilustrativas nas perguntas sobre combinações, padrões, cores e efeitos. As instruções sobre combinações, padrões e efeitos esclarecem que as cores usadas no espaço podem ser diferentes das imagens. A pergunta sobre cores pede que o participante observe quais cores lhe agradam e como se sente. Os arquivos de mídia não foram copiados.

## 7. Avalie esse Briefing

A introdução pede a opinião do participante para aprimorar o briefing.

| Pergunta | Tipo | Obrigatória | Opções e regras |
| --- | --- | --- | --- |
| Nos diga, de 1 a 5, o que você achou deste briefing? | Classificação | Não | Estrelas de 1 a 5: 1 é “péssimo” e 5 é “excelente”. |
| Qualquer comentário adicional será muito bem-vindo! | Parágrafo | Não | |

## Termo de adesão, privacidade e complemento

- O [Termo de Adesão Decor Pintura](https://drive.google.com/file/d/10ZFSwmVHybvuaYTYE4lW5XspLN7tZa67/view), vinculado no formulário, é um PDF de três páginas datado de **16/10/2024**. Prevê serviço por ambiente, prazo de cinco dias úteis após pagamento integral e recebimento dos insumos, envio dos insumos em um dia útil após solicitação e levantamento preciso de medidas como insumo expresso. Também trata de alterações de escopo, comunicação, responsabilidades, reembolso, dados pessoais, direitos autorais, uso de imagens em portfólio e foro.
- O PDF indica **R$ 200 por ambiente**, menciona parcelamento com juros e pede envio de comprovante. Emanuel confirmou que o termo está desatualizado e que valem os preços das specs (**R$ 250 por ambiente para Pintura**, conforme o [catálogo do MVP](mvp-card-checkout.md#L110)). A versão vigente do termo ainda precisa ser identificada; o aceite antes da cobrança e a confirmação pelo Asaas seguem a issue #69.
- A Política de Privacidade é referenciada na introdução e no campo de aceite. O endereço citado no PDF (`www.urbanadobrasil.com/politicadeprivacidade`) retornou 404 em consulta direta; a versão vigente da política não foi confirmada.
- Para menores de 18 anos, o PDF referencia um Termo de Consentimento Informado assinado pelo responsável legal. O [script de atendimento](scripts/URBA_Atendimento%20Inicial_Script_.md#L167) aponta para o [mesmo complemento](https://forms.gle/kkXEz1XFrVDhH6uh9) para espaços de crianças ou adolescentes. O conteúdo desse complemento não foi levantado aqui.

## Comparação com o provisório de Decor Interiores

| Tema | [Provisório de Interiores](briefing-privado-t04.md#L138) | Formulário de Pintura |
| --- | --- | --- |
| Medidas | Largura e comprimento em campos numéricos; pé-direito opcional. | Pede planta em vista superior com todas as medidas em um upload; não há campos numéricos separados. |
| Fotos e vídeo | Ao menos uma foto no primeiro envio; vídeo opcional em campo próprio. | Upload obrigatório do espaço aceita PDF, imagem ou vídeo, sem mínimo independente por tipo. Outro upload recebe referências opcionais em imagem ou vídeo. |
| Respostas do cliente | Observações opcionais. | Perguntas estruturadas sobre uso, expectativas, orçamento e preferências de pintura, além do bloco opcional de avaliação. |
| Identificação e aceite | O provisório pertence à jornada que registra o aceite antes do pagamento. | Coleta e-mail automaticamente, separa PF/PJ para emissão fiscal e pede confirmação do termo e da política no formulário. |

Para a primeira versão, preservar o fluxo de perguntas, fotos e consentimentos conforme as [decisões do MVP](mvp-decisoes-ceo.md). O complemento para menores ainda precisa ser conferido na fonte. O formulário de Pintura não define os requisitos de Interiores, Fachada ou Reforma.
