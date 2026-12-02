import { spawnSync } from 'node:child_process';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../', import.meta.url));
const scripts = [
  'verify-agent-note-tree.ts',
  'verify-agent-note-format.ts',
  'verify-archived-agent-notes.ts',
];

for (const script of scripts) {
  const result = spawnSync(
    process.execPath,
    [join(root, '.agents/skills/write-notes-like-deepseek/scripts', script)],
    { cwd: root, stdio: 'inherit' },
  );
  if (result.error) console.error(result.error.message);
  if (result.status !== 0) process.exit(result.status ?? 1);
}
