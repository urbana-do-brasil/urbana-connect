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
- `api_server.py.patched`: o `api_server.py` da imagem base com o registro das
  duas rotas. É o arquivo efetivamente copiado para a imagem.
- `resume_endpoints.patch`: o delta revisável em relação à base, para a próxima
  atualização do Hermes.
- `Dockerfile.resume`: imagem `urbana-hermes-resume`.

## Atualizar a base

1. Suba a nova imagem base e extraia `gateway/platforms/api_server.py`.
2. Aplique `resume_endpoints.patch` com `patch -p1` (ou reaplique as duas rotas e
   os dois handlers).
3. Gere o novo `api_server.py.patched` e o novo patch.
4. Rode `python3 -m unittest gateway.test_resume_capability` (o Dockerfile já
   executa no build) e repita o teste integrado na HML.

A imagem exige que os arquivos sejam legíveis pelo usuário `hermes` (uid 10000);
o Dockerfile usa `--chmod=0644`.
