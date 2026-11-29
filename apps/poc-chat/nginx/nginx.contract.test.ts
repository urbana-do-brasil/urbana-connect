import { readFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";

const nginxDirectory = dirname(fileURLToPath(import.meta.url));
const appRoot = resolve(nginxDirectory, "..");
const repositoryRoot = resolve(appRoot, "../..");
const readApp = (relativePath: string) =>
  readFileSync(resolve(appRoot, relativePath), "utf8");
const readRepository = (relativePath: string) =>
  readFileSync(resolve(repositoryRoot, relativePath), "utf8");

describe("poc-chat container contract", () => {
  it("keeps the browser surface to chat, local operator controls and health", () => {
    const template = readApp("nginx/default.conf.template");

    expect(template).toMatch(
      /location\s+~\*?\s+"?\^\/api\/poc\/conversations\/\(manual-/,
    );
    expect(template).toMatch(/\/messages\$\s*"?\s*\{/);
    expect(template).toMatch(/location\s+~\*?\s+"?\^\/api\/poc\/conversations\/\(manual-[^\n]+\)\$"?\s*\{/);
    expect(template).toMatch(/location\s*=\s*\/health\s*\{/);
    expect(template).toContain("human/messages|ownership/urba|payment-proof/approve");
    expect(template).toContain("location /api/operator/");
    expect(template).toContain("location /api/briefing/architect/");
    expect(template).toContain("location /briefing-assets/");
    expect(template).toContain("location /briefing/");
    expect(template).toContain("location /fiscal-assets/");
    expect(template).toContain("location /pagamento/dados-fiscais/");
    expect(template).toMatch(/location\s+\/api\/\s*\{\s*return\s+404;/s);
    expect(template).toContain("# No other API route is proxied by default.");
    expect(template).toMatch(/try_files\s+\$uri\s*=404;/);
    expect(template).toMatch(/location\s+~\s+\^\/painel\/revisao\/\?\$\s*\{/);
    expect(template).toMatch(/location\s+~\s+\^\/painel\/\?\$\s*\{/);
  });

  it("replaces browser authorization with the server-side POC token and preserves the operator token separately", () => {
    const template = readApp("nginx/default.conf.template");

    expect(template.match(
      /proxy_set_header Authorization "Bearer \$\{HERMES_POC_API_TOKEN\}";/g,
    )).toHaveLength(3);
    expect(template).toContain("proxy_set_header Authorization $http_authorization;");
    expect(template).toMatch(/proxy_set_header\s+Proxy-Authorization\s+""/);
    expect(template).not.toMatch(/add_header\s+Access-Control-Allow-Origin/);
    expect(template).not.toMatch(/proxy_pass\s+http:\/\/hermes/);
  });

  it("proxies the protected briefing page with the application upload limit", () => {
    const template = readApp("nginx/default.conf.template");
    const start = template.indexOf("location /briefing/");
    const end = template.indexOf("location /api/", start);
    const briefing = template.slice(start, end);

    expect(start).toBeGreaterThan(-1);
    expect(end).toBeGreaterThan(start);
    expect(briefing).toContain("proxy_pass http://urbana_connect_poc;");
    expect(briefing).toContain("client_max_body_size 110m;");
    expect(briefing).toContain("proxy_set_header Cookie $http_cookie;");
    expect(briefing).not.toContain("HERMES_POC_API_TOKEN");
    expect(briefing).toMatch(/\$request_method\s*!~\s*\^\(GET\|POST\|PUT\)\$/);
  });

  it("has a Node 24 build stage and an unprivileged Nginx runtime", () => {
    const dockerfile = readApp("Dockerfile");
    const runtimeStage = dockerfile.slice(dockerfile.indexOf("\nFROM ", 1));

    expect(dockerfile).toMatch(/^FROM node:24-alpine/m);
    expect(dockerfile).toMatch(/^RUN npm ci/m);
    expect(dockerfile).toMatch(/^RUN npm run build/m);
    expect(runtimeStage).toMatch(/^FROM nginxinc\/nginx-unprivileged:/m);
    expect(runtimeStage).not.toMatch(/node(?:js)?\s+(?:server|dist|run)/i);
    expect(runtimeStage).toMatch(/USER 101(?::101)?/);
  });

  it("generates the token-bearing configuration in a runtime temporary path", () => {
    const entrypoint = readApp("docker-entrypoint.d/10-poc-token.sh");
    const dockerfile = readApp("Dockerfile");
    const compose = readRepository("infra/local-poc/docker-compose.poc.yml");

    expect(entrypoint).toMatch(/HERMES_POC_API_TOKEN/);
    expect(entrypoint).toMatch(/envsubst/);
    expect(dockerfile).toContain("/docker-entrypoint.d/10-poc-token.sh");
    expect(compose).toMatch(/\/etc\/nginx\/conf\.d/);
    expect(compose).toMatch(/tmpfs:/);
  });

  it("builds the backend image from the current source and preserves local compose wiring", () => {
    const backendDockerfile = readRepository("apps/urbana-connect-api/Dockerfile.poc.runtime-jar");
    const compose = readRepository("infra/local-poc/docker-compose.poc.yml");

    expect(backendDockerfile).toMatch(/^FROM eclipse-temurin:21-jdk-jammy AS build/m);
    expect(backendDockerfile).toContain("COPY gradle.properties .");
    expect(backendDockerfile).toMatch(/\.\/gradlew --no-daemon clean bootJar/);
    expect(backendDockerfile).toMatch(/COPY --from=build \/workspace\/app\/build\/libs\/\*\.jar app\.jar/);
    expect(backendDockerfile).not.toMatch(/COPY build\/libs\/[^\n]+ app\.jar/);

    expect(compose).toMatch(/urbana-connect:\s*\n\s+build:\s*\n\s+context: \.\.\/\.\.\/apps\/urbana-connect-api/);
    expect(compose).toMatch(/dockerfile: Dockerfile\.poc\.runtime-jar/);
    expect(compose).toMatch(/poc-chat:\s*\n\s+build:[\s\S]*?depends_on:\s*\n\s+urbana-connect:\s*\n\s+condition: service_healthy/);
    expect(compose).toContain("HERMES_POC_API_TOKEN: ${HERMES_INTERNAL_TOOL_TOKEN");
    expect(compose).toContain("BRIEFING_BASE_URL: ${BRIEFING_BASE_URL:-http://localhost:3000}");
    expect(compose).toContain("ASAAS_ENABLED: ${ASAAS_ENABLED:-false}");
    expect(compose).toContain("PAYMENTS_POC_API_ENABLED: ${PAYMENTS_POC_API_ENABLED:-false}");
  });
});
