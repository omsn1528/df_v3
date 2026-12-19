import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ROOT = path.resolve(__dirname, '..');

const PORT = Number(process.env.PORT_APP || 3000);
const INDEX_PATH = path.join(__dirname, 'index.html');
const ZIP_PATH = path.join(ROOT, 'DataFlow-AndroidStudio.zip');
const APK_PATH = path.join(ROOT, 'app/build/outputs/apk/debug/app-debug.apk');
const APK_ZIP_PATH = path.join(__dirname, 'DataFlow-debug-apk.zip');

function safeStat(filePath) {
  try {
    return fs.statSync(filePath);
  } catch {
    return null;
  }
}

function fileSha256(filePath) {
  try {
    const hash = crypto.createHash('sha256');
    hash.update(fs.readFileSync(filePath));
    return hash.digest('hex');
  } catch {
    return null;
  }
}

function sendFile(res, filePath, contentType, downloadName = null) {
  const st = safeStat(filePath);
  if (!st || !st.isFile()) {
    res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('File not found');
    return;
  }
  const headers = {
    'Content-Type': contentType,
    'Content-Length': st.size,
    'Cache-Control': 'no-store, no-cache, must-revalidate',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
  };
  if (downloadName) {
    headers['Content-Disposition'] = `attachment; filename="${downloadName}"`;
  }
  res.writeHead(200, headers);
  fs.createReadStream(filePath).pipe(res);
}

function sendJsonBundle(res, filePath, filename, mime) {
  const st = safeStat(filePath);
  if (!st || !st.isFile()) {
    res.writeHead(404, { 'Content-Type': 'application/json; charset=utf-8', 'X-Content-Type-Options': 'nosniff' });
    res.end(JSON.stringify({ error: 'File not found' }));
    return;
  }
  const buf = fs.readFileSync(filePath);
  const sha256 = crypto.createHash('sha256').update(buf).digest('hex');
  const json = JSON.stringify({
    filename,
    mime,
    size: buf.length,
    sha256,
    base64: buf.toString('base64'),
  });
  res.writeHead(200, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(json),
    'Cache-Control': 'no-store, no-cache, must-revalidate',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
  });
  res.end(json);
}

const server = http.createServer((req, res) => {
  let urlPath = '/';
  try {
    urlPath = decodeURIComponent((req.url || '/').split('?')[0]);
  } catch {
    res.writeHead(400, { 'Content-Type': 'text/plain; charset=utf-8', 'X-Content-Type-Options': 'nosniff' });
    res.end('Bad Request');
    return;
  }

  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.writeHead(405, { 'Content-Type': 'text/plain; charset=utf-8', 'X-Content-Type-Options': 'nosniff' });
    res.end('Method Not Allowed');
    return;
  }

  if (urlPath === '/' || urlPath === '/index.html') {
    if (req.method === 'HEAD') {
      const st = safeStat(INDEX_PATH);
      res.writeHead(st ? 200 : 404, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end();
      return;
    }
    sendFile(res, INDEX_PATH, 'text/html; charset=utf-8');
    return;
  }

  if (urlPath === '/download/DataFlow-AndroidStudio.zip') {
    sendFile(res, ZIP_PATH, 'application/zip', 'DataFlow-AndroidStudio.zip');
    return;
  }

  if (urlPath === '/download/DataFlow-debug-apk.zip') {
    sendFile(res, APK_ZIP_PATH, 'application/zip', 'DataFlow-debug-apk.zip');
    return;
  }

  if (urlPath === '/download/app-debug.apk' || urlPath === '/download/DataFlow-debug.apk') {
    sendFile(res, APK_PATH, 'application/vnd.android.package-archive', 'DataFlow-debug.apk');
    return;
  }

  if (urlPath === '/api/bundle/apk') {
    sendJsonBundle(res, APK_PATH, 'DataFlow-debug.apk', 'application/vnd.android.package-archive');
    return;
  }

  if (urlPath === '/api/bundle/apk-zip') {
    sendJsonBundle(res, APK_ZIP_PATH, 'DataFlow-debug-apk.zip', 'application/zip');
    return;
  }

  if (urlPath === '/api/bundle/project-zip') {
    sendJsonBundle(res, ZIP_PATH, 'DataFlow-AndroidStudio.zip', 'application/zip');
    return;
  }

  if (urlPath === '/api/artifacts') {
    const zipSt = safeStat(ZIP_PATH);
    const apkSt = safeStat(APK_PATH);
    const apkZipSt = safeStat(APK_ZIP_PATH);
    const payload = JSON.stringify({
      appName: 'DataFlow',
      packageId: 'app.viday',
      versionName: '2.1',
      versionCode: 3,
      zipAvailable: Boolean(zipSt?.isFile()),
      zipSize: zipSt?.size ?? 0,
      zipSha256: zipSt?.isFile() ? fileSha256(ZIP_PATH) : null,
      apkAvailable: Boolean(apkSt?.isFile()),
      apkSize: apkSt?.size ?? 0,
      apkSha256: apkSt?.isFile() ? fileSha256(APK_PATH) : null,
      apkZipAvailable: Boolean(apkZipSt?.isFile()),
      apkZipSize: apkZipSt?.size ?? 0,
      apkZipSha256: apkZipSt?.isFile() ? fileSha256(APK_ZIP_PATH) : null,
    });
    res.writeHead(200, {
      'Content-Type': 'application/json; charset=utf-8',
      'Cache-Control': 'no-store, no-cache, must-revalidate',
    });
    res.end(payload);
    return;
  }

  res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('Not Found');
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`DataFlow preview & artifact server listening on http://0.0.0.0:${PORT}`);
});
