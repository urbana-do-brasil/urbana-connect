# Decor Interiores — referência do Google Forms

Primeiro levantamento visual para o [MVP da issue #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69). A fonte é o [editor de Briefing Decor](https://docs.google.com/forms/d/18tdCWqmLOkP1g_Oe9YfJnBy6mdSjSXqPTyQhGvEuD9A/edit) e sua [prévia de participante](https://docs.google.com/forms/d/18tdCWqmLOkP1g_Oe9YfJnBy6mdSjSXqPTyQhGvEuD9A/preview). Foram consultadas apenas a configuração e a prévia, sem enviar a ficha ou acessar respostas.

| Arquivo | Conteúdo |
| --- | --- |
| [`formulario.json`](formulario.json) | As 11 seções na ordem original, 36 perguntas, instruções, links, tipos, obrigatoriedade, opções, validações, caminhos PF/PJ e tema. Os números de seção começam em 1. `aposSecao` registra os desvios; quando não aparece, segue a ordem normal. |
| [`imagens.json`](imagens.json) | 82 associações entre pergunta, opção e imagem local, com SHA-256. Uma imagem é reaproveitada em duas opções; são 81 arquivos distintos nas opções. |
| [`imagens/`](imagens/) | Os arquivos servidos pelo formulário, incluindo a capa. As imagens não passaram por conversão nem recompressão. |

## Disposição para reproduzir

- Capa horizontal de 1916 × 477, seguida da ficha em uma coluna central, com fundo lilás claro, destaque roxo e cartões brancos. Fonte **League Spartan**; valores do tema em `formulario.json`.
- Manter os cabeçalhos, descrições e perguntas na ordem das seções. Asteriscos só nas perguntas obrigatórias. Escolha única usa círculos; as perguntas que aceitam várias escolhas usam caixas. Cada imagem fica junto à sua opção, na ordem do original; as dimensões de exibição registradas ajudam a preservar a disposição.
- Manter o [vídeo de orientação](https://youtu.be/XYjfZPQwnbw) entre o upload de referências e o levantamento de medidas, como na fonte. O vídeo de orientação é diferente do vídeo que a cliente pode anexar.
- O original contém **34 perguntas obrigatórias e duas opcionais**: upload de ideias ou referências e comentário final. A **nota de 1 a 5 é obrigatória em Interiores**, ao contrário de Pintura.

Esta é uma referência da fonte, não uma página de compra. Na implementação, aplicar as [decisões aprovadas para o MVP](../../mvp-decisoes-ceo.md), inclusive a etapa fiscal, o aceite antes da cobrança e a regra de materiais. Os links de termo e política registram o que o formulário original mostra; não confirmam que os textos sejam as versões vigentes. O complemento de consentimento para menores é uma fonte separada e não faz parte deste levantamento.
