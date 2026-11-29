# Formulários oficiais no briefing — recorte Interiores

Implementação do recorte de formulários oficiais da [spec #69](https://github.com/urbana-do-brasil/urbana-connect/issues/69), começando por **Decor Interiores**.

## Escopo entregue

- A página do briefing liberado lê a ficha oficial do serviço em `GET /briefing/{token}/api/form` e renderiza capa, seções, perguntas, instruções, opções com imagem, campos obrigatórios/opcionais, vídeo de orientação e uploads.
- As respostas são salvas por pergunta (`answers` é um mapa `questionId -> valores`) e persistidas no rascunho. O ID segue a posição original (`s6-q2`), inclusive quando uma seção é filtrada.
- O envio para revisão exige todas as respostas obrigatórias visíveis e os uploads obrigatórios, além das regras anteriores de medidas e fotos.
- O painel da arquiteta mostra as respostas agrupadas por seção, permite marcar **uma pergunta específica** para correção e registra `correctionQuestionIds`.
- O cliente em `CHANGES_REQUESTED` edita somente as perguntas liberadas. Mudar outra resposta retorna `409 BRIEFING_FIELD_NOT_REQUESTED` com `fields: ["answers.<id>"]`.
- Uploads oficiais ficam associados à pergunta (`questionId`), aceitam imagem, vídeo e PDF e podem ser substituídos apenas quando a pergunta foi liberada.
- A ficha de Interiores foi copiada para os recursos da aplicação, com as 82 associações de imagem do manifesto e a capa.

## Decisão de produto aplicada

A ficha oficial contém blocos de aceite de termos e de dados fiscais (PF/PJ, nome, CPF/CNPJ, e-mail e endereço). Esses blocos **não são renderizados no briefing**: a decisão da CEO os move para o checkout, e dados fiscais não passam pela Urba nem pelo briefing. A seção não fiscal “Vamos nos conhecer melhor” é preservada na posição do caminho PF.

Os JSONs originais continuam intactos em `docs/formularios-originais/`; a filtragem é declarativa em `BriefingFormCatalog`.

## Contrato

- `GET /briefing/{token}/api/form`: ficha pública da sessão autenticada.
- `PUT /briefing/{token}/api/draft`: aceita `answers`.
- `POST /briefing/{token}/api/files?kind=...&questionId=...`: upload vinculado à pergunta; `DOCUMENT` aceita PDF.
- `POST /api/briefing/architect/{briefingId}/review`: aceita `correctionQuestionIds`; `FORM_ANSWERS` é incluído automaticamente.
- `GET /api/briefing/architect/{briefingId}`: devolve `answers`, `form`, `correctionQuestionIds` e `questionId` nos anexos.
- `StateResponse` do cliente devolve `answers`, `formVersion`, `correctionQuestionIds` e `questionId` nos anexos.

## Fontes e versão

- `briefing-forms/decor-interiores/formulario.json`
- `briefing-forms/decor-interiores/imagens.json`
- `static/briefing-assets/forms/decor-interiores/*`

A versão da ficha é o SHA-256 do JSON. O ID da pergunta não muda quando uma seção fiscal é filtrada.

## Lacunas reais

- **Pintura, Fachada e Reforma** continuam fechadas em `BriefingFormPolicy`, como antes. O leitor dos quatro JSONs e o motor de caminhos condicionais já existem e são testados com Fachada, mas faltam copiar os assets de imagem (Pintura, Fachada e Reforma) e validar a ficha com a arquiteta antes de habilitar.
- O limite de arquivos ainda é o global de 5 fotos e 1 vídeo, não os 10 arquivos por pergunta do formulário original. PDFs têm limite configurável (`BRIEFING_MAX_DOCUMENT_BYTES`, padrão 20 MB), menor que os 100 MB do original.
- O painel mostra todas as seções da ficha; para os serviços com caminho condicional, ele ainda não esconde seções não percorridas.
- Os testes Playwright existentes não foram atualizados para preencher as perguntas oficiais e para os novos seletores; não foram executados neste recorte.
- Termos, consentimento de menores, dados fiscais, multiambiente e avisos continuam fora deste recorte.
