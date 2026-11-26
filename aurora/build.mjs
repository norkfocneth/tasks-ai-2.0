import { build } from 'esbuild';
import { createHash } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';

const result = await build({
  entryPoints: ['src/home.jsx'], bundle: true, minify: true, write: false,
  outfile: 'home.js', jsx: 'automatic', target: 'chrome90',
  define: { 'process.env.NODE_ENV': '"production"' },
});
const code = result.outputFiles.find(f => f.path.endsWith('.js')).text.replace(/<\/script/gi, '<\\/script');
const css = 'html,body,#root{margin:0;width:100%;height:100%;overflow:hidden;background:transparent}' +
  result.outputFiles.find(f => f.path.endsWith('.css')).text;
const hash = createHash('sha256').update(code).digest('base64');
const html = `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="Content-Security-Policy" content="default-src 'none';script-src 'sha256-${hash}';style-src 'unsafe-inline';connect-src 'none';base-uri 'none';form-action 'none'"><style>${css}</style></head><body><div id="root"></div><script>${code}</script></body></html>`;
const dir = new URL('../app/src/main/assets/aurora/',import.meta.url);
await mkdir(dir, { recursive: true });
await writeFile(new URL('home.html',dir),html);
