// Zero-dependency static server for the MyCinema mobile web layer.
//
// The app is plain ES modules, so it cannot be opened with file:// (the browser
// blocks module loading from the filesystem). Run `npm start` instead — this
// serves www/ over http://localhost:4173 with the right MIME types.
//
// It also understands HTTP Range requests, which keeps <video> seeking correct
// if you ever drop sample clips into www/media/.

import { createServer } from 'node:http';
import { exec } from 'node:child_process';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';
import { extname, join, normalize, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../www/', import.meta.url));
const port = Number(process.env.PORT) || 4173;

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.mp4': 'video/mp4',
  '.webm': 'video/webm',
  '.mkv': 'video/x-matroska',
  '.vtt': 'text/vtt; charset=utf-8',
  '.srt': 'text/plain; charset=utf-8'
};

function resolve(urlPath) {
  const clean = decodeURIComponent(urlPath.split('?')[0].split('#')[0]);
  const target = normalize(join(root, clean));
  if (!target.startsWith(root.endsWith(sep) ? root : root + sep)) return null;
  return target;
}

const server = createServer(async (request, response) => {
  const pathname = request.url === '/' ? '/index.html' : request.url;
  const filePath = resolve(pathname);
  if (!filePath) {
    response.writeHead(403).end('Forbidden');
    return;
  }

  let info;
  try {
    info = await stat(filePath);
  } catch {
    // Unknown paths fall back to the shell so deep links keep working.
    try {
      const fallback = join(root, 'index.html');
      info = await stat(fallback);
      return send(request, response, fallback, info);
    } catch {
      response.writeHead(404).end('Not found');
      return;
    }
  }

  if (info.isDirectory()) {
    const index = join(filePath, 'index.html');
    try {
      info = await stat(index);
      return send(request, response, index, info);
    } catch {
      response.writeHead(404).end('Not found');
      return;
    }
  }

  return send(request, response, filePath, info);
});

function send(request, response, filePath, info) {
  const type = MIME[extname(filePath).toLowerCase()] || 'application/octet-stream';
  const headers = {
    'Content-Type': type,
    'Cache-Control': 'no-store',
    'Accept-Ranges': 'bytes'
  };

  const range = request.headers.range;
  if (range && /^bytes=\d*-\d*$/.test(range)) {
    const [startText, endText] = range.replace('bytes=', '').split('-');
    const start = startText ? Number(startText) : 0;
    const end = endText ? Number(endText) : info.size - 1;
    if (start >= info.size || end >= info.size || start > end) {
      response.writeHead(416, { 'Content-Range': `bytes */${info.size}` }).end();
      return;
    }
    response.writeHead(206, {
      ...headers,
      'Content-Range': `bytes ${start}-${end}/${info.size}`,
      'Content-Length': end - start + 1
    });
    createReadStream(filePath, { start, end }).pipe(response);
    return;
  }

  response.writeHead(200, { ...headers, 'Content-Length': info.size });
  if (request.method === 'HEAD') return response.end();
  createReadStream(filePath).pipe(response);
}

server.listen(port, () => {
  const url = `http://localhost:${port}/`;
  console.log(`\n  MyCinema Mobile\n  ${url}\n  root: ${root}\n  Ctrl+C to stop\n`);
  if (process.argv.includes('--open')) {
    exec(process.platform === 'win32' ? `start "" "${url}"` : `open "${url}"`);
  }
});
