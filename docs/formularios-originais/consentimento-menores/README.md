# Consentimento para espaços de menores — referência do Google Forms

Fonte: [editor do Termo de Consentimento Informado](https://docs.google.com/forms/d/1Nl_xit-STS0q5Ux8OZmg6W63nzx4fB0oENWK47YqTxk/edit) e [prévia para o responsável](https://docs.google.com/forms/d/1Nl_xit-STS0q5Ux8OZmg6W63nzx4fB0oENWK47YqTxk/preview). Foram consultadas a configuração e a prévia, sem enviar o formulário nem acessar respostas.

[`formulario.json`](formulario.json) guarda o texto integral, a ordem, as regras dos campos, o link de privacidade e o tema visual. A [capa original](imagens/capa.png) foi guardada sem alteração.

| Seção | Conteúdo observado |
| --- | --- |
| Abertura | Apresentação do termo para espaços destinados a pessoas menores de 18 anos e link para a Política de Privacidade. O Forms coleta o e-mail da conta automaticamente. |
| Dados do Responsável Legal | Nome completo, CPF, endereço completo, contato e e-mail. |
| Dados da Criança ou Adolescente | Nome completo e data de nascimento, com ano e sem horário. |
| Termo de Consentimento Informado | Texto com cinco cláusulas, seguido da caixa de declaração de ciência e concordância. |

Os oito campos da ficha são obrigatórios. O e-mail coletado automaticamente pelo Google Forms aparece além do e-mail informado na seção do responsável. Essa é uma configuração da fonte, não uma decisão de duplicar a coleta no MVP.

## Ajustes aprovados para o MVP

| Ponto | Original | Decisão para o MVP |
| --- | --- | --- |
| Prazo | Um mês após a conclusão do projeto. | Três meses a partir da data real de entrega registrada pela arquiteta, para dados e materiais de todo o projeto. |
| Contato para exercer direitos | Marcadores sem preenchimento no texto. | `juridico@urbanadobrasil.com` e `(83) 98213-9699`. |
| CPF | A instrução pede só números; a validação exige pontuação. | Mostrar a máscara `000.000.000-00`, aceitar com ou sem pontuação, validar o CPF e guardar os 11 dígitos. |
| Aceite | O responsável preenche os dados e marca a caixa obrigatória de concordância. | Manter o formato e registrar o aceite do termo separadamente, antes da cobrança. |

O JSON mantém a configuração original para rastreabilidade. A [decisão da CEO](../../mvp-decisoes-ceo.md#crianças-e-adolescentes) registra os ajustes de produto; a liberação ao público continua condicionada à validação jurídica do documento atualizado.
