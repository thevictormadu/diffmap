// Makes a Git project with one very large uncommitted change: about 290 changed methods, nearly all of them in one package,
// and one class with 40 of them. Everything in it is made up, and it is the same every time.
//   node samples/large.mjs <new folder> [topics, 1 to 8]     fewer topics make a smaller change
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';

const root = process.argv[2];
if (!root || existsSync(root)) {
  console.error('Give the path of a folder that does not exist yet.');
  process.exit(1);
}
let seed = 7;
const below = (n) => (seed = (seed * 48271) % 2147483647) % n;

const TOPICS = ['Parcel', 'Route', 'Carrier', 'Label', 'Pickup', 'Return', 'Depot', 'Manifest'].slice(0, Number(process.argv[3] ?? 8));
const ROLES = [
  { name: 'Controller', pack: 'api', annotation: '@RestController', methods: 5, calls: ['Service'], count: 6 },
  { name: 'Service', pack: 'service', annotation: '@Service', methods: 11, calls: ['Mapper', 'Repository', 'Client', 'Validator', 'Service'], count: 8 },
  { name: 'Validator', pack: 'service', annotation: '@Component', methods: 6, calls: ['Repository'], count: 5 },
  { name: 'Mapper', pack: 'mapping', annotation: '@Component', methods: 6, calls: [], count: 6 },
  { name: 'Repository', pack: 'data', annotation: '@Repository', methods: 6, calls: [], count: 6 },
  { name: 'Client', pack: 'client', annotation: '@Component', methods: 5, calls: ['Mapper'], count: 4 },
];
const classes = ROLES.flatMap((role) => TOPICS.slice(0, role.count).map((topic) => (
  { name: topic + role.name, pack: `shop.delivery.${role.pack}`, role, methods: role.methods })));
// The class that does too much, and a few files elsewhere.
const planner = { name: 'DeliveryPlanner', pack: 'shop.delivery.service', role: { ...ROLES[1], calls: ['Service', 'Mapper', 'Repository', 'Client', 'Validator'] }, methods: 40 };
const others = [['Money', 'shop.common'], ['Clock', 'shop.common'], ['InvoiceService', 'shop.billing']].map(([name, pack]) => (
  { name, pack, role: { annotation: '', calls: [] }, methods: 3 }));
const all = [...classes, planner, ...others];
const ofRole = (role) => classes.filter((c) => c.role.name === role);
for (const cls of all) {
  cls.rows = Array.from({ length: cls.methods }, (_, i) => {
    const targets = cls.role.calls.length === 0 ? [] : Array.from({ length: 1 + below(3) }, () => {
      const options = ofRole(cls.role.calls[below(cls.role.calls.length)]).filter((c) => c !== cls);
      const to = options[below(options.length)];
      return { to, method: below(to.methods) };
    });
    if (cls === planner && i % 9 === 0) targets.push({ to: others[2], method: i % 3 });
    // About one in four is deleted, and one in five is new. A deleted method is called by nobody afterwards.
    return { kind: ['changed', 'deleted', 'changed', 'new', 'changed', 'deleted', 'changed', 'changed', 'new', 'changed', 'changed'][below(11)], targets };
  });
}

const VERBS = ['load', 'plan', 'assign', 'check', 'store', 'merge', 'price', 'notify', 'close', 'split'];
const methodName = (i) => VERBS[i % VERBS.length] + (i < VERBS.length ? '' : ['', 'All', 'Late', 'Batch'][Math.floor(i / VERBS.length)]);
const field = (c) => c.name[0].toLowerCase() + c.name.slice(1);
const there = (row, after) => row.kind !== (after ? 'deleted' : 'new');

function source(cls, after) {
  const rows = cls.rows.map((row, i) => ({ ...row, i })).filter((row) => there(row, after));
  const calls = (row) => row.targets.filter(({ to, method }) => there(to.rows[method], after));
  const used = [...new Set(rows.flatMap((row) => calls(row).map((t) => t.to)))];
  const web = cls.role.name === 'Controller';
  const imports = [...used.filter((c) => c.pack !== cls.pack).map((c) => `import ${c.pack}.${c.name};`),
    ...(cls.role.annotation ? [`import org.springframework.${web ? 'web.bind.annotation' : 'stereotype'}.*;`] : [])];
  const body = rows.map((row) => [
    ...(web ? [`    @GetMapping("/${field(cls).replace('Controller', '')}/${methodName(row.i).toLowerCase()}")`] : []),
    `    public int ${methodName(row.i)}(int amount) {`,
    `        int total = amount${after && row.kind === 'changed' ? ' + 1' : ''};`,
    ...calls(row).map(({ to, method }) => `        total += ${field(to)}.${methodName(method)}(total);`),
    '        return total;', '    }'].join('\n'));
  return [`package ${cls.pack};`, '', ...imports, '', ...(cls.role.annotation ? [cls.role.annotation] : []), `public class ${cls.name} {`,
    ...used.map((c) => `    private final ${c.name} ${field(c)} = new ${c.name}();`), '', body.join('\n\n'), '}', ''].join('\n');
}
function write(after) {
  for (const cls of all) {
    const path = join(root, 'src/main/java', cls.pack.replaceAll('.', '/'), `${cls.name}.java`);
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, source(cls, after));
  }
}
const git = (...args) => execFileSync('git', ['-c', 'user.name=Sample', '-c', 'user.email=sample@example.com', ...args], { cwd: root });

mkdirSync(root, { recursive: true });
writeFileSync(join(root, 'shop.iml'), '<?xml version="1.0"?>\n<module type="JAVA_MODULE" version="4"><component name="NewModuleRootManager"><content url="file://$MODULE_DIR$"><sourceFolder url="file://$MODULE_DIR$/src/main/java" isTestSource="false"/></content><orderEntry type="sourceFolder" forTests="false"/></component></module>\n');
write(false);
git('init', '-q');
git('add', '.');
git('commit', '-qm', 'Before');
write(true);
console.log(`${all.length} files, ${all.reduce((sum, c) => sum + c.methods, 0)} changed methods, ${planner.methods} of them in ${planner.name}`);
