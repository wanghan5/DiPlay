import { cpSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

// Cloudflare serves only the OTA API. The public download page is the plain
// GitHub Pages site from the repository's site/ directory.
const root = dirname(dirname(fileURLToPath(import.meta.url)));
const output = join(root, 'dist');
const publicPage = (process.env.PUBLIC_SITE_URL || 'https://wanghan5.github.io/DiPlay/')
  .replace(/\/+$/, '') + '/';

rmSync(output, { recursive: true, force: true });
mkdirSync(output, { recursive: true });

writeFileSync(join(output, 'index.html'), `<!doctype html>
<html lang="en">
  <head>
    <meta charset="utf-8">
    <meta http-equiv="refresh" content="0; url=${publicPage}">
    <title>DiPlay</title>
    <script>location.replace(${JSON.stringify(publicPage)} + location.search + location.hash);</script>
  </head>
  <body>
    <p><a href="${publicPage}">DiPlay</a></p>
  </body>
</html>
`, 'utf8');

cpSync(join(root, 'public'), output, { recursive: true });
console.log(`OTA-only Pages output in ${output}; / redirects to ${publicPage}`);
