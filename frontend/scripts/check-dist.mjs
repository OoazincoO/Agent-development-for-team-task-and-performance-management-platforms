import { readdir, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('../dist/', import.meta.url));
const forbidden = [/demo-pass/, /example\.com/, /["']demo["']/];

async function files(dir) {
  const found = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) found.push(...(await files(path)));
    else found.push(path);
  }
  return found;
}

const hits = [];
for (const path of await files(root)) {
  const text = await readFile(path, 'utf8');
  for (const pattern of forbidden) {
    if (pattern.test(text)) hits.push(`${path} matches ${pattern}`);
  }
}

if (hits.length > 0) {
  console.error('生产包包含演示账号或默认演示租户：');
  for (const hit of hits) console.error(`- ${hit}`);
  process.exit(1);
}

console.log('dist 未包含 demo-pass、example.com 或演示租户 demo');
