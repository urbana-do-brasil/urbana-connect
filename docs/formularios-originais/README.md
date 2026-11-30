# Formulários oficiais do MVP

Cada serviço tem sua própria referência de layout, extraída do editor e da prévia do Google Forms. Os arquivos descrevem a ficha original; a implementação também segue as [decisões aprovadas para o MVP](../mvp-decisoes-ceo.md).

| Serviço | Seções | Perguntas | Obrigatórias | Opções com imagem |
| --- | ---: | ---: | ---: | ---: |
| [Decor Interiores](interiores/README.md) | 11 | 36 | 34 | 82 |
| [Decor Pintura](pintura/README.md) | 7 | 27 | 24 | 32 |
| [Decor Fachada](fachada/README.md) | 10 | 28 | 26 | 48 |
| [Decor Reforma](reforma/README.md) | 11 | 36 | 34 | 82 |

Em cada pasta, `formulario.json` guarda seções, perguntas, opções, regras, caminhos, tema e referências às imagens. `imagens.json` liga cada imagem à sua pergunta e opção, com SHA-256. `imagens/` contém os arquivos servidos pelo formulário, incluindo a capa, sem conversão nem recompressão.

Os formulários usam uma coluna central com capa horizontal, fonte League Spartan, fundo lilás claro, cartões brancos e destaque roxo. As imagens ilustrativas aparecem junto às respectivas opções. Os caminhos e a obrigatoriedade são específicos de cada ficha: **a nota é opcional em Pintura e obrigatória nos outros três serviços**. O comentário final e o envio de referências são opcionais nos quatro.

O [Termo de Consentimento Informado para espaços de menores](consentimento-menores/README.md) fica separado dos quatro briefings. Os links e textos registram o material original; a extração não valida os documentos para uso público. Não foram consultadas respostas de clientes.
