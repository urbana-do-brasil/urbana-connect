# Formulários oficiais — Decor Interiores, Fachada e Reforma

Para reproduzir as fichas, veja as [extrações da prévia e das imagens originais](formularios-originais/README.md).

Levantamento na edição do Google Forms para a [issue #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69). A referência de [Decor Pintura](briefing-oficial-decor-pintura.md) está separada. Este inventário descreve os formulários existentes e não aprova campos para o MVP. Não foram consultadas respostas de clientes.

| Serviço | Documento no Google Forms | Título para o participante | Seções / perguntas |
| --- | --- | --- | --- |
| Interiores | [Briefing Decor](https://docs.google.com/forms/d/18tdCWqmLOkP1g_Oe9YfJnBy6mdSjSXqPTyQhGvEuD9A/edit) | Decor | 11 / 36 |
| Fachada | [Briefing Decor Fachada](https://docs.google.com/forms/d/113iB38Ze86CS61Cy-Ce71snY9O2OtaqvJpIC72WtZcE/edit) | Fachada | 10 / 28 |
| Reforma | [Briefing Decor Reforma](https://docs.google.com/forms/d/1gWgq1-GgEh-AutYZlZ54L0Zgkl4eZmV3IqQc49lX1NY/edit) | Decor | 11 / 36 |

Os três documentos são distintos. “Briefing Decor” está listado como Interiores com base no nome usado no [script de atendimento](scripts/URBA_Atendimento%20Inicial_Script_.md#L200) e no conteúdo voltado a ambientes internos; o título exibido não usa a palavra “Interiores”. O script repete o mesmo link no bloco “Briefing Decor” e no de Reforma, por isso a identificação acima usa os documentos de edição.

**Reforma:** ao abrir a edição, o Forms avisou que não encontrou as pastas dos uploads e que a coleta de respostas só seria retomada após restauração. Foi possível ler a configuração ao dispensar o aviso. A pasta não foi restaurada.

**Decisão validada pela CEO:** no MVP, o primeiro envio exige fotos e um desenho simples com as medidas, que pode ser feito à mão. O vídeo é aceito e recomendado, mas opcional; a arquiteta pode pedi-lo na revisão. Interiores e Reforma também pedem medidas e fotos de móveis que a cliente quiser reaproveitar; Reforma inclui tomadas e a localização dos interruptores no desenho; Fachada usa a fachada ou o muro externo. Os formulários oficiais têm um upload que aceita PDF, imagem e vídeo sem exigir um arquivo de cada tipo. Ver [decisões da CEO](mvp-decisoes-ceo.md).

## Seções 1 a 4 — abertura e dados fiscais

As perguntas e opções abaixo aparecem nos três formulários. A introdução referencia a política de privacidade e diz que o briefing coleta preferências, necessidades e orçamento para a consultoria; Fachada especifica fachada ou muro externo. Todos coletam automaticamente o e-mail do participante.

| Seção | Pergunta | Opções ou descrição |
| --- | --- | --- |
| 1 — Decor / Fachada | Conheça nosso Termo de Adesão Decor e Política de Privacidade. | Em Fachada, o rótulo é “Termo de Adesão Decor Fachada”. Opção: “Confirmo ter lido e compreendido o Termo de Adesão e Política de Privacidade e concordo com todos os seus termos e condições.” |
| 1 | O serviço é para Pessoa Física ou Jurídica? | Pessoa Física; Pessoa Jurídica. |
| 2 — Dados da Empresa | Nome da Empresa | |
| 2 | CNPJ | Descrição: `00.000.000/0001-00`. |
| 2 | E-mail | |
| 2 | Endereço Completo | |
| 3 — Vamos nos conhecer melhor | Como você prefere que a nossa equipe se refira a você? | Ela / Dela (Feminino); Ele / Dele (Masculino); Elu / Delu (Neutro); Prefiro não responder. |
| 3 | Conta pra gente: é a sua primeira vez contratando arquiteto/design? | Sim, é a minha primeira vez! (Não entendo muito do processo ainda); Não, já contratei antes e já conheço um pouco de como funciona. |
| 3 | Qual é a sua ocupação? | Microempreendor; Assalariado; Outro. |
| 4 — Dados Pessoais | Nome Completo | |
| 4 | CPF | Descrição: `000.000.000-00`. |
| 4 | E-mail | |
| 4 | Endereço Completo | Exemplo com logradouro, número, bairro, cidade e CEP. |

As seções 2 e 4 informam que os dados são para emissão da nota fiscal. O roteamento PF → seção 3 → seção 4 → seção 5 e PJ → seção 2 → seção 5 foi conferido diretamente em Interiores; nos outros dois, foram observadas as mesmas saídas das seções 2, 3 e 4. A pergunta PF/PJ é obrigatória e de escolha única nos três. Em Interiores, confirmou-se também que o aceite é obrigatório, com exatamente uma seleção. Os três exibem o aceite no briefing legado; para o MVP, vale o aceite antes da cobrança e o [catálogo das specs](mvp-card-checkout.md#L107). Os documentos vinculados pelos três formulários não foram validados como termos e política vigentes.

## Seção 5 — Conheçendo o Espaço

Tipos, obrigatoriedade e configurações de upload abaixo foram conferidos no editor para cada serviço em que o campo aparece.

| Pergunta | Serviço | Tipo | Obrigatória | Opções ou regra |
| --- | --- | --- | --- | --- |
| O espaço é alugado? | Interiores e Reforma | Múltipla escolha | Sim | Sim; Não. |
| Como você usa ou quer utilizar esse espaço? | Interiores e Reforma | Parágrafo | Sim | |
| O que você imagina para esse espaço? | Todos | Parágrafo | Sim | |
| Quanto quer gastar para transforma-ló? | Todos | Parágrafo | Sim | |
| Se você já tem ideias ou preferências, insira aqui algumas delas. | Todos | Upload | Não | Imagens ou vídeos curtos; até 10 arquivos, 100 MB por arquivo. |
| Insira o levantamento de medidas, imagens e vídeos curtos do espaço. | Todos | Upload | Sim | PDF, imagem ou vídeo; até 10 arquivos, 100 MB por arquivo. |

**Interiores e Reforma:** o upload obrigatório pede um desenho da planta em vista superior com todas as medidas. **Fachada:** pede um desenho da vista frontal da fachada ou muro externo com todas as medidas. Os três exibem antes do upload um vídeo de orientação sobre levantamento de medidas e indicam o WhatsApp para dúvidas. A configuração exige o preenchimento do campo de upload, sem exigir separadamente planta, foto e vídeo por tipo de arquivo.

## Interiores e Reforma — seções 6 a 11

As perguntas, a ordem e as opções abaixo coincidem nos dois documentos consultados. A seção 6 convida a selecionar mais de uma preferência. Para os tipos, a obrigatoriedade e as imagens, consulte as extrações individuais de [Interiores](formularios-originais/interiores/README.md) e [Reforma](formularios-originais/reforma/README.md).

| Seção | Pergunta | Opções ou descrição |
| --- | --- | --- |
| 6 — Conheçendo o estilo | Quais destes estilos mais lhe agradam? | Clássico; Contemporâneo; Moderno; Industrial; Minimalista; Escandinavo; Rústico; Boho; Hygge; Retrô; Vintage; Romântico; Provençal. |
| 6 | Você gosta de mistura de estilos? | Sim; Não. |
| 6 | Quais cores lhe agradam? | [Grupos de cores](briefing-oficial-decor-pintura.md#6-conheçendo-o-estilo). |
| 6 | Quais cores você NÃO gostaria para esse espaço? | |
| 7 — Pintura | Quais combinações mais lhe agrada? | Claro; Escuro; Contrastante; Monocromático; Tons Pastel; Vibrante. |
| 7 | Quais padrões mais lhe agradam? | [Mesmas 14 opções de padrões de Pintura](briefing-oficial-decor-pintura.md#6-conheçendo-o-estilo). |
| 7 | Você está disposto a gastar um pouco mais por esses efeitos? | Cimento Queimado; Cimento Queimado Colorido; Marmorizado; Não. |
| 8 — Revestimentos ou adesivos | Quais tipos de revestimento mais lhe agradam? | Geométrico; Revestimento 3D; Cimento queimado; Madeirado; Ripado; Granilite; Tijolinho; Pedra natural; Hexagonal; Pedra marmorizada. |
| 9 — Mobiliários e decoração | Quais desses tipos de móveis mais lhe agradam? | Mobiliário aberto; Mobiliário fechado; Mobiliário semiaberto. |
| 9 | Você prefere ter tapetes? | Sim; Não. |
| 9 | Quais cortinas mais te agradam? | Cortina de varão; Cortina de rolo; Cortina Persiana. A descrição permite mais de uma opção. |
| 9 | Quais dessas madeiras mais lhe agradam? | Madeiras claras; Madeiras escuras; Madeiras coloridas. A descrição permite mais de uma opção. |
| 9 | Quais desses quadros mais lhe agradam? | Não quero quadros; Tipografia; Geométrico; Grafite; Natureza; Urbano; Esportes; Música; Geek; Asiático; Pop art; Silhueta; Ilustração. A descrição permite mais de uma opção. |
| 10 — Plantas e Iluminação | Você gostaria de ter plantas? | Sim, plantas REAIS; Sim, plantas ARTIFICIAIS; Não. |
| 10 | Você está disposto a gastar um pouco mais para ter uma iluminação diferenciada? | Sim; Não. |
| 11 — Avalie esse Briefing | Nos diga, de 1 a 5, o que você achou deste briefing? | 1 é “péssimo”; 5 é “excelente”. |
| 11 | Qualquer comentário adicional será muito bem-vindo! | |

## Fachada — seções 6 a 10

A escolha entre revestimento e pintura é **obrigatória**, de escolha única, e define a próxima seção. As seções 7 e 8 encaminham para a seção 9. Os tipos, a obrigatoriedade e as imagens estão na [extração de Fachada](formularios-originais/fachada/README.md).

| Seção | Pergunta | Opções ou descrição |
| --- | --- | --- |
| 6 — Conheçendo o estilo | Quais combinações mais lhe agrada? | Claro; Escuro; Contrastante; Monocromático; Tons Pastel; Vibrante. |
| 6 | Quais cores lhe agradam? | [Grupos de cores](briefing-oficial-decor-pintura.md#6-conheçendo-o-estilo). |
| 6 | Quais cores você NÃO gostaria para esse espaço? | |
| 6 | Você deseja aplicar revestimento ou pintura? | “Revestimento (Alta durabilidade e custo) 💰💰” → seção 8; “Pintura (Versátil e durável) 💰” → seção 7. |
| 7 — Pintura | Quais padrões mais lhe agradam? | [Mesmas 14 opções de padrões de Pintura](briefing-oficial-decor-pintura.md#6-conheçendo-o-estilo). |
| 7 | Você está disposto a gastar um pouco mais por esses efeitos? | Cimento Queimado; Cimento Queimado Colorido; Marmorizado; Não. |
| 8 — Revestimento | Quais revestimentos mais lhe agradam? | Revestimento 3D; Ladrilho hidráulico; Revestimento madeirado; Pedras Naturais; Cimento queimado; Tijolinho; Brise com tijolos (permite entrada de ventilação natural); Kobogó; Revestimento Mosaico; Revestimento liso claro; Revestimento liso escuro; Revestimento marmorizado claro; Revestimento marmorizado escuro. |
| 9 — Plantas e Iluminação | Você gostaria de ter plantas? | Sim, plantas REAIS; Sim, plantas ARTIFICIAIS; Não. |
| 9 | Você gostaria de ter uma iluminação de destaque? | Sim; Não. |
| 10 — Avalie esse Briefing | Nos diga, de 1 a 5, o que você achou deste briefing? | 1 é “péssimo”; 5 é “excelente”. |
| 10 | Qualquer comentário adicional será muito bem-vindo! | |

## Comparação com o provisório de Interiores

| Tema | [Provisório de Interiores](briefing-privado-t04.md#L138) | Interiores e Reforma oficiais | Fachada oficial |
| --- | --- | --- | --- |
| Medidas | Largura e comprimento obrigatórios; pé-direito opcional. | Planta em vista superior com todas as medidas, enviada no upload obrigatório. | Vista frontal de fachada ou muro externo com todas as medidas, enviada no upload obrigatório. |
| Fotos e vídeos | Pelo menos uma foto obrigatória no primeiro envio; vídeo opcional. | Upload obrigatório aceita PDF, imagem ou vídeo, sem mínimo separado por tipo. Upload de referências é opcional. | Mesma configuração de upload, com desenho frontal. |
| Respostas | Observações opcionais. | Campos estruturados sobre uso, imóvel alugado, expectativas, orçamento e preferências de decoração. | Expectativas, orçamento e preferências, com caminhos distintos para pintura e revestimento. |
| Dados e aceite | Aceite registrado na jornada antes da cobrança. | E-mail automático, dados fiscais PF/PJ e aceite no Forms legado. | E-mail automático, dados fiscais PF/PJ e aceite no Forms legado. |

Para a primeira versão, preservar o fluxo de perguntas, fotos e consentimentos conforme as [decisões do MVP](mvp-decisoes-ceo.md). Ver também a [extração separada do complemento para espaços de crianças e adolescentes](formularios-originais/consentimento-menores/README.md).
