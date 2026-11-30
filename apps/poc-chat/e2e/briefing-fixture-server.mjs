/* global process, URL */
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(
  new URL('../../urbana-connect-api/src/main/resources/static/briefing-assets/', import.meta.url),
);
const port = Number(process.env.BRIEFING_FIXTURE_PORT ?? 4174);

const contentTypes = new Map([
  ['.html', 'text/html; charset=utf-8'],
  ['.css', 'text/css; charset=utf-8'],
  ['.js', 'text/javascript; charset=utf-8'],
  ['.png', 'image/png'],
  ['.jpg', 'image/jpeg'],
  ['.jpeg', 'image/jpeg'],
  ['.webp', 'image/webp'],
]);

function safeAssetPath(pathname) {
  const relative = normalize(pathname.slice('/briefing-assets/'.length));
  if (relative.startsWith('..') || relative.includes('\0')) {
    return null;
  }
  return join(root, relative);
}

const server = createServer(async (request, response) => {
  const url = new URL(request.url ?? '/', 'http://127.0.0.1');
  try {
    if (url.pathname.startsWith('/briefing-assets/')) {
      const asset = safeAssetPath(url.pathname);
      if (!asset) {
        response.writeHead(400).end();
        return;
      }
      const body = await readFile(asset);
      response.writeHead(200, {
        'content-type': contentTypes.get(extname(asset)) ?? 'application/octet-stream',
        'cache-control': 'no-store',
      });
      response.end(body);
      return;
    }
    if (/^\/briefing\/[A-Za-z0-9_-]+$/.test(url.pathname)) {
      const verified = request.headers['x-briefing-fixture-verified'] === 'true';
      const body = await readFile(join(root, verified ? 'app.html' : 'verify.html'));
      response.writeHead(200, {
        'content-type': 'text/html; charset=utf-8',
        'cache-control': 'no-store',
      });
      response.end(body);
      return;
    }
    response.writeHead(404).end();
  } catch {
    response.writeHead(404).end();
  }
});

server.listen(port, '127.0.0.1', () => {
  process.stdout.write(`briefing fixture listening on ${port}\n`);
});
