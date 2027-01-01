import { cpSync, rmSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

// Cloudflare serves both the static download page from the repository's site/
// directory and the OTA Functions under /api. GitHub Pages is not required.
const root = dirname(dirname(fileURLToPath(import.meta.url)));
const projectRoot = dirname(root);
const output = join(root, 'dist');

function run(command, args) {
  const result = spawnSync(command, args, { cwd: projectRoot, stdio: 'inherit' });
  if (result.status !== 0) process.exit(result.status ?? 1);
}

// Regenerate the fork's page links and optional total download count before
// copying the static site into the Pages output.
run('python3', [join(projectRoot, 'scripts', 'build_site.py')]);
run('python3', [join(projectRoot, 'scripts', 'download_count.py')]);

rmSync(output, { recursive: true, force: true });
cpSync(join(projectRoot, 'site'), output, { recursive: true });
cpSync(join(root, 'public'), output, { recursive: true });

console.log(`Assembled download page and OTA Functions output in ${output}`);
