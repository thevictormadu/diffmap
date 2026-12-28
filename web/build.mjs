// Builds one self-contained page: everything is inline and its policy blocks every network request.
//   node build.mjs --out <dir>   writes <dir>/diffmap/map.html
//   node build.mjs --tests       bundles the tests into build/tests
import { build } from 'esbuild';
import { copyFile, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const here = import.meta.dirname;
const common = { bundle: true, logLevel: 'warning', absWorkingDir: here };

if (process.argv.includes('--tests')) {
  const outdir = join(here, 'build/tests');
  await rm(outdir, { recursive: true, force: true });
  const tests = (await readdir(join(here, 'test'))).filter((f) => f.endsWith('.test.ts'));
  await build({
    ...common, entryPoints: tests.map((f) => `test/${f}`), outdir,
    platform: 'node', format: 'cjs', outExtension: { '.js': '.cjs' },
  });
} else {
  const outArg = process.argv.indexOf('--out');
  const out = join(outArg > 0 ? process.argv[outArg + 1] : join(here, 'build/page'), 'diffmap');
  const bundle = await build({
    ...common, entryPoints: ['src/main.ts'], write: false, minify: true,
    platform: 'browser', format: 'iife', target: 'chrome120', legalComments: 'inline',
  });
  const script = bundle.outputFiles[0].text.replaceAll('</script', '<\\/script');
  const read = (name) => readFile(join(here, 'src', name), 'utf8');
  const style = await read('style.css');
  const page = (await read('page.html'))
    .replace('/*STYLE*/', () => '\n' + style)
    .replace('/*SCRIPT*/', () => script);
  await mkdir(out, { recursive: true });
  await writeFile(join(out, 'map.html'), page);
  await copyFile(join(here, 'node_modules/elkjs/LICENSE.md'), join(out, 'elkjs-LICENSE.md'));
}
