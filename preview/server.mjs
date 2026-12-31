import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ROOT = path.resolve(__dirname, '..');

const PORT = Number(process.env.PORT_APP || 3000);
const INDEX_PATH = path.join(__dirname, 'index.html');
const ZIP_PATH = path.join(ROOT, 'DataFlow-AndroidStudio.zip');
const APK_PATH = path.join(ROOT, 'app/build/outputs/apk/release/app-release.apk');
const APK_ZIP_PATH = path.join(__dirname, 'DataFlow-v2.4-apk.zip');

const MANIFEST_URL =
  'https://github.com/omsn1528/df_v3/releases/download/latest/latest-update.json';
const RELEASE_APK_URLS = [
  'https://github.com/omsn1528/df_v3/releases/download/latest/DataFlow-v2.4.apk',
];
const RELEASE_PAGE_URL = 'https://github.com/omsn1528/df_v3/releases/tag/latest';

let inFlightApkSync = null;
let lastSyncAttemptMs = 0;
let lastSyncOkMs = 0;

function safeStat(filePath) {
  try {
    return fs.statSync(filePath);
  } catch {
    return null;
  }
}

function isZipMagic(buf) {
  return buf && buf.length >= 50_000 && buf[0] === 0x50 && buf[1] === 0x4b && buf[2] === 0x03 && buf[3] === 0x04;
}

function computeCrc32(buf) {
  if (typeof zlib.crc32 === 'function') {
    return zlib.crc32(buf) >>> 0;
  }
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    crc ^= buf[i];
    for (let j = 0; j < 8; j++) {
      crc = (crc >>> 1) ^ (crc & 1 ? 0xedb88320 : 0);
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function createStoredZipBuffer(entryName, dataBuf) {
  const nameBuf = Buffer.from(entryName, 'utf8');
  const crc = computeCrc32(dataBuf);
  const size = dataBuf.length >>> 0;

  const now = new Date();
  const dosTime = ((now.getHours() & 0x1f) << 11) | ((now.getMinutes() & 0x3f) << 5) | ((now.getSeconds() >> 1) & 0x1f);
  const dosDate = (((Math.max(1980, now.getFullYear()) - 1980) & 0x7f) << 9) | (((now.getMonth() + 1) & 0x0f) << 5) | (now.getDate() & 0x1f);

  const lfh = Buffer.alloc(30 + nameBuf.length);
  lfh.writeUInt32LE(0x04034b50, 0);
  lfh.writeUInt16LE(20, 4);
  lfh.writeUInt16LE(0x0800, 6); // UTF-8
  lfh.writeUInt16LE(0, 8); // STORE (APK is already compressed ZIP)
  lfh.writeUInt16LE(dosTime, 10);
  lfh.writeUInt16LE(dosDate, 12);
  lfh.writeUInt32LE(crc, 14);
  lfh.writeUInt32LE(size, 18);
  lfh.writeUInt32LE(size, 22);
  lfh.writeUInt16LE(nameBuf.length, 26);
  lfh.writeUInt16LE(0, 28);
  nameBuf.copy(lfh, 30);

  const cdh = Buffer.alloc(46 + nameBuf.length);
  cdh.writeUInt32LE(0x02014b50, 0);
  cdh.writeUInt16LE(20, 4);
  cdh.writeUInt16LE(20, 6);
  cdh.writeUInt16LE(0x0800, 8);
  cdh.writeUInt16LE(0, 10);
  cdh.writeUInt16LE(dosTime, 12);
  cdh.writeUInt16LE(dosDate, 14);
  cdh.writeUInt32LE(crc, 16);
  cdh.writeUInt32LE(size, 20);
  cdh.writeUInt32LE(size, 24);
  cdh.writeUInt16LE(nameBuf.length, 28);
  cdh.writeUInt16LE(0, 30);
  cdh.writeUInt16LE(0, 32);
  cdh.writeUInt16LE(0, 34);
  cdh.writeUInt16LE(0, 36);
  cdh.writeUInt32LE(0, 38);
  cdh.writeUInt32LE(0, 42);
  nameBuf.copy(cdh, 46);

  const cdOffset = lfh.length + dataBuf.length;
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(0, 4);
  eocd.writeUInt16LE(0, 6);
  eocd.writeUInt16LE(1, 8);
  eocd.writeUInt16LE(1, 10);
  eocd.writeUInt32LE(cdh.length, 12);
  eocd.writeUInt32LE(cdOffset, 16);
  eocd.writeUInt16LE(0, 20);

  return Buffer.concat([lfh, dataBuf, cdh, eocd]);
}

function writeAtomic(targetPath, buf) {
  fs.mkdirSync(path.dirname(targetPath), { recursive: true });
  const tmpPath = `${targetPath}.tmp-${process.pid}-${Date.now()}`;
  fs.writeFileSync(tmpPath, buf);
  fs.renameSync(tmpPath, targetPath);
}

function ensureApkZipFromLocal() {
  const apkSt = safeStat(APK_PATH);
  const zipSt = safeStat(APK_ZIP_PATH);
  if (apkSt?.isFile() && apkSt.size >= 50_000 && (!zipSt?.isFile() || zipSt.mtimeMs < apkSt.mtimeMs)) {
    const apkBuf = fs.readFileSync(APK_PATH);
    if (isZipMagic(apkBuf)) {
      const zipBuf = createStoredZipBuffer('DataFlow-v2.4.apk', apkBuf);
      writeAtomic(APK_ZIP_PATH, zipBuf);
      return true;
    }
  }
  return Boolean(apkSt?.isFile() && zipSt?.isFile());
}

async function syncApkFromGitHubRelease() {
  const candidates = [];
  try {
    const mRes = await fetch(MANIFEST_URL, {
      redirect: 'follow',
      headers: { 'User-Agent': 'DataFlow-Preview/2.4' },
      signal: AbortSignal.timeout(8_000),
    });
    if (mRes.ok) {
      const mJson = await mRes.json();
      if (mJson?.signedApkUrl) candidates.push(mJson.signedApkUrl);
    }
  } catch {
    // Fall through to static fallbacks
  }
  for (const fallbackUrl of RELEASE_APK_URLS) {
    if (!candidates.includes(fallbackUrl)) candidates.push(fallbackUrl);
  }
  for (const url of candidates) {
    try {
      const res = await fetch(url, {
        redirect: 'follow',
        headers: { 'User-Agent': 'DataFlow-Preview/2.4' },
        signal: AbortSignal.timeout(15_000),
      });
      if (!res.ok) continue;
      const arr = new Uint8Array(await res.arrayBuffer());
      const buf = Buffer.from(arr);
      if (!isZipMagic(buf)) continue;
      writeAtomic(APK_PATH, buf);
      const zipBuf = createStoredZipBuffer('DataFlow-v2.4.apk', buf);
      writeAtomic(APK_ZIP_PATH, zipBuf);
      lastSyncOkMs = Date.now();
      return true;
    } catch {
      // Try next fallback asset
    }
  }
  return false;
}

async function ensureLatestApk({ forceRefresh = false } = {}) {
  ensureApkZipFromLocal();
  const apkSt = safeStat(APK_PATH);
  const zipSt = safeStat(APK_ZIP_PATH);
  const bothReady = Boolean(apkSt?.isFile() && apkSt.size >= 50_000 && zipSt?.isFile() && zipSt.size >= 50_000);
  const now = Date.now();

  if (bothReady && !forceRefresh && now - lastSyncOkMs < 90_000) {
    return true;
  }
  if (!bothReady && !forceRefresh && now - lastSyncAttemptMs < 15_000) {
    return false;
  }
  if (!inFlightApkSync) {
    lastSyncAttemptMs = now;
    inFlightApkSync = syncApkFromGitHubRelease().finally(() => {
      inFlightApkSync = null;
    });
  }
  const ok = await inFlightApkSync;
  return ok || bothReady;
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

const server = http.createServer(async (req, res) => {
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

  if (urlPath === '/download/DataFlow-v2.4-apk.zip' || urlPath === '/download/DataFlow-debug-apk.zip') {
    await ensureLatestApk();
    sendFile(res, APK_ZIP_PATH, 'application/zip', 'DataFlow-v2.4-apk.zip');
    return;
  }

  if (
    urlPath === '/download/DataFlow-v2.4.apk' ||
    urlPath === '/download/app-release.apk' ||
    urlPath === '/download/app-debug.apk' ||
    urlPath === '/download/DataFlow-debug.apk'
  ) {
    await ensureLatestApk();
    if (safeStat(APK_PATH)?.isFile()) {
      sendFile(res, APK_PATH, 'application/vnd.android.package-archive', 'DataFlow-v2.4.apk');
    } else {
      res.writeHead(302, { Location: RELEASE_APK_URLS[0] });
      res.end();
    }
    return;
  }

  if (urlPath === '/api/bundle/apk') {
    await ensureLatestApk();
    sendJsonBundle(res, APK_PATH, 'DataFlow-v2.4.apk', 'application/vnd.android.package-archive');
    return;
  }

  if (urlPath === '/api/bundle/apk-zip') {
    await ensureLatestApk();
    sendJsonBundle(res, APK_ZIP_PATH, 'DataFlow-v2.4-apk.zip', 'application/zip');
    return;
  }

  if (urlPath === '/api/bundle/project-zip') {
    sendJsonBundle(res, ZIP_PATH, 'DataFlow-AndroidStudio.zip', 'application/zip');
    return;
  }

  if (urlPath === '/api/artifacts') {
    const forceRefresh = (req.url || '').includes('refresh=1');
    await Promise.race([
      ensureLatestApk({ forceRefresh }),
      new Promise((resolve) => setTimeout(resolve, 6_000)),
    ]);
    const zipSt = safeStat(ZIP_PATH);
    const apkSt = safeStat(APK_PATH);
    const apkZipSt = safeStat(APK_ZIP_PATH);
    const payload = JSON.stringify({
      appName: 'DataFlow',
      packageId: 'app.viday',
      versionName: '2.4',
      versionCode: 6,
      releaseUrl: RELEASE_PAGE_URL,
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
  ensureLatestApk().catch(() => {});
});
