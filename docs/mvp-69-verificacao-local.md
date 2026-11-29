# MVP #69 — verificação local

## Pré-requisitos

- JDK 21 (`JAVA_HOME`; neste ambiente, `~/.sdkman/candidates/java/21.0.12-tem`).
- Docker em execução.
- Node.js 24 e dependências instaladas em `apps/poc-chat`.
- Google Chrome disponível para o Playwright.

## Comando único

```bash
./scripts/verify-mvp69.sh          # backend + Vitest + build
./scripts/verify-mvp69.sh --e2e    # inclui Playwright, requer o stack local
```

O script configura `DOCKER_HOST` para o soquete do Docker Desktop e usa `--maxWorkers=2` no Vitest para evitar timeouts por contenção. O Playwright roda com um worker para manter os cenários estáveis.

## Evidência já obtida

| Verificação | Resultado |
| --- | --- |
| Backend com Testcontainers | 809 testes, 0 falhas, 0 erros, 0 ignorados |
| Catálogo das quatro fichas | carrega JSONs e confere a presença de todas as imagens copiadas |
| Vitest | 105 testes, 0 falhas |
| TypeScript + ESLint + build | passaram |
| Playwright (workers=1) | 20 passaram; 2 smoke live ignorados por exigirem stack externo |

## Stack local

Siga [`infra/local-poc/README.md`](../infra/local-poc/README.md). Use apenas `.env.poc` local, contatos fictícios e Asaas sandbox. Os recursos pagos e destrutivos continuam desligados por padrão. Não habilite modelos pagos da Meta nem cobrança real.

## Limites desta verificação

- O fluxo conversacional multiambiente ainda está em implementação separada.
- O cenário Playwright das fichas oficiais usa o fixture legado; a ficha oficial está coberta por testes Java e pelo catálogo, não por um percurso de navegador completo.
- O ensaio de homologação e o parecer da CEO são etapas separadas.
