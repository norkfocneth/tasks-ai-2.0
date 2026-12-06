import { execFileSync } from 'node:child_process';
import { copyFile, mkdir, readdir, rm, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';

const require = createRequire(import.meta.url);
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.resolve(__dirname, '../app/src/main/assets/ui');
const fontsOutDir = path.join(outDir, 'fonts');
const fontsSrcDir = path.join(__dirname, 'src/fonts');

await rm(outDir, { recursive: true, force: true });
await mkdir(fontsOutDir, { recursive: true });

// 1. Compile Tailwind CSS using @tailwindcss/cli directly via process.execPath (Windows-safe, never npx)
const twPkgPath = require.resolve('@tailwindcss/cli/package.json');
const twPkg = require(twPkgPath);
const twBinRel = typeof twPkg.bin === 'string' ? twPkg.bin : twPkg.bin?.tailwindcss;
if (!twBinRel) {
  throw new Error('Could not resolve @tailwindcss/cli binary entry');
}
const twEntry = path.resolve(path.dirname(twPkgPath), twBinRel);
const cssIn = path.join(__dirname, 'src/styles/app.css');
const cssOut = path.join(outDir, 'app.css');

execFileSync(process.execPath, [twEntry, '-i', cssIn, '-o', cssOut, '--minify'], {
  cwd: __dirname,
  stdio: 'inherit',
});

// 2. Bundle React entry with esbuild (Chrome 90+, IIFE, minified)
await build({
  entryPoints: [path.join(__dirname, 'src/main.jsx')],
  bundle: true,
  minify: true,
  target: ['chrome90'],
  format: 'iife',
  jsx: 'automatic',
  outfile: path.join(outDir, 'app.js'),
  define: {
    'process.env.NODE_ENV': '"production"',
  },
});

// 3. Copy local Manrope TTF fonts
const fontFiles = (await readdir(fontsSrcDir)).filter(f => f.endsWith('.ttf'));
await Promise.all(
  fontFiles.map(f => copyFile(path.join(fontsSrcDir, f), path.join(fontsOutDir, f))),
);

// 4. Write hardened offline index.html with strict CSP
const csp = [
  "default-src 'self' https://appassets.androidplatform.net",
  "script-src 'self' https://appassets.androidplatform.net",
  "style-src 'self' 'unsafe-inline' https://appassets.androidplatform.net",
  "font-src 'self' https://appassets.androidplatform.net",
  "img-src 'self' data: https://appassets.androidplatform.net",
  "connect-src 'self' https://appassets.androidplatform.net",
  "object-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
].join('; ') + ';';

const html = `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover,user-scalable=no">
  <meta http-equiv="Content-Security-Policy" content="${csp}">
  <title>Task AI</title>
  <link rel="stylesheet" href="./app.css">
</head>
<body>
  <div id="root"></div>
  <script src="./app.js"></script>
</body>
</html>
`;

await writeFile(path.join(outDir, 'index.html'), html, 'utf8');
console.log(`Built TaskAI Aurora UI bundle -> ${outDir} (fonts: ${fontFiles.length})`);
