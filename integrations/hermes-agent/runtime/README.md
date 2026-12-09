# Runtime do Hermes com a retomada PEE-103

O backend do Urbana Connect já chama dois endpoints internos ao devolver uma
conversa da arquiteta para a Urba:

- `POST /api/internal/v1/sessions/{id}/context-sync`
- `POST /api/internal/v1/sessions/{id}/resume-decide`

O runtime oficial não os expõe. Este diretório mantém a menor extensão possível
sobre a imagem base fixada:

- `resume_capability.py`: implementação dos endpoints. O `context-sync` grava no
  transcript apenas as mensagens ainda ausentes (deduplicadas por
  `sourceMessageId`), sem chamar o modelo e sem gerar saída ao cliente. O
  `resume-decide` responde `WAIT`: a conversa volta para a Urba e a próxima
  mensagem é respondida com o contexto sincronizado, sem mensagem proativa.
- `resume_endpoints.patch`: registra as duas rotas no servidor fornecido pela
  base oficial.
- `Dockerfile.resume`: aplica o patch e executa os testes de contrato no build.

## Publicação em homologação

O workflow **Hermes de homologação** publica no pacote privado
`ghcr.io/urbana-do-brasil/urbana-hermes-resume` após um push em `hml`.
O resumo da execução registra os digests da candidata e da reserva inicial
depois que um runner limpo baixa as duas com permissão de leitura.

A candidata parte da revisão integrada em `hml`. A reserva inicial usa a
revisão fixa do runtime já testado no QA do Asaas. Use os digests do resumo
no ensaio de reversão, no qual a versão reserva precisa continuar uma sessão
usada pela candidata. Essa prova antecede a primeira implantação.

## Atualizar a base

1. Atualize o digest da base no Dockerfile e execute o build.
2. Se o patch falhar, revise o registro das duas rotas no arquivo da nova base
   e regenere `resume_endpoints.patch`.
3. Com o build e os testes verdes, repita o teste integrado em homologação.

A imagem exige que os arquivos sejam legíveis pelo usuário `hermes` (uid 10000);
o Dockerfile usa `--chmod=0644`.
