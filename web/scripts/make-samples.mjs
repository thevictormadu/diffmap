// Writes the fixed Phase 0 samples. Run: node scripts/make-samples.mjs
import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';

function builder(base) {
  const model = { groups: [], files: [], classes: [], members: [], edges: [], flows: [], unresolved: [] };
  const ids = new Map();
  return {
    model,
    group(name) { model.groups.push({ id: `package:${name}`, name, kind: 'package' }); },
    file(name, status, classes, groupId = null, layerLabel = null) {
      const fileId = `${base}/${name}`;
      model.files.push({ id: fileId, groupId, layerLabel, path: fileId, status });
      const add = (c, parentClassId) => {
        const id = parentClassId ? `${parentClassId}.${c.name}` : `shop.${c.name}`;
        model.classes.push({ id, fileId, parentClassId, name: c.name, kind: c.kind ?? 'class' });
        for (const [signature, memberStatus, ...reasons] of c.methods) {
          const memberId = `${id}#${signature}`;
          ids.set(`${c.name}.${signature.slice(0, signature.indexOf('('))}`, memberId);
          model.members.push({
            id: memberId, classId: id, kind: 'method', signature, status: memberStatus,
            attention: { level: reasons.length ? 'look_hard' : 'normal', reasons }, contentHash: '',
          });
        }
        (c.nested ?? []).forEach((n) => add(n, id));
      };
      classes.forEach((c) => add(c, null));
    },
    call(from, to, certainty = 'exact') {
      const [f, t] = [ids.get(from), ids.get(to)];
      if (!f || !t) throw new Error(`Unknown call ${from} -> ${to}`);
      const order = model.edges.filter((e) => e.from === f).length + 1;
      model.edges.push({ from: f, to: t, kind: 'calls', certainty, order, context: null, callSites: [{ line: 10 + order }] });
    },
  };
}

const small = builder('src/main/java/shop');
small.file('OrderController.java', 'new', [{ name: 'OrderController', methods: [['createOrder(OrderRequest)', 'new']] }]);
small.file('OrderService.java', 'new', [
  { name: 'OrderService', methods: [['placeOrder(OrderRequest)', 'new'], ['validate(OrderRequest)', 'new']] },
  { name: 'PriceCalculator', methods: [['total(OrderRequest)', 'new']] },
]);
small.file('OrderRepository.java', 'existing', [
  { name: 'OrderRepository', kind: 'interface', methods: [['save(Order)', 'existing', 'Writes to database']] },
]);
small.file('EmailSender.java', 'new', [{ name: 'EmailSender', methods: [['sendReceipt(Order)', 'new']] }]);
small.call('OrderController.createOrder', 'OrderService.placeOrder');
for (const to of ['OrderService.validate', 'PriceCalculator.total', 'OrderRepository.save', 'EmailSender.sendReceipt']) {
  small.call('OrderService.placeOrder', to);
}

// Two feature packages with layer packages inside them.
const grouped = builder('src/main/java/shop');
for (const feature of ['order', 'payment']) grouped.group(feature);
const layered = (feature, layer, name, status, methods, kind = 'class') =>
  grouped.file(`${feature}/${layer}/${name}.java`, status, [{ name, kind, methods }], `package:${feature}`, layer);
layered('order', 'controller', 'OrderController', 'changed', [['createOrder(OrderRequest)', 'changed'], ['cancelOrder(long)', 'new']]);
layered('order', 'service', 'OrderService', 'changed', [['placeOrder(OrderRequest)', 'changed'], ['cancel(long)', 'new'], ['validate(OrderRequest)', 'new']]);
layered('order', 'repository', 'OrderRepository', 'existing', [['save(Order)', 'existing', 'Writes to database'], ['findById(long)', 'existing']], 'interface');
layered('payment', 'service', 'PaymentService', 'changed', [['charge(Order)', 'changed'], ['refund(Order)', 'new']]);
layered('payment', 'client', 'PaymentGateway', 'new', [['send(Payment)', 'new', 'Leaves the application']]);
layered('payment', 'repository', 'PaymentRepository', 'existing', [['save(Payment)', 'existing', 'Writes to database']], 'interface');
grouped.call('OrderController.createOrder', 'OrderService.placeOrder');
grouped.call('OrderController.cancelOrder', 'OrderService.cancel');
grouped.call('OrderService.placeOrder', 'OrderService.validate');
grouped.call('OrderService.placeOrder', 'OrderRepository.save');
grouped.call('OrderService.placeOrder', 'PaymentService.charge');
grouped.call('OrderService.cancel', 'OrderRepository.findById');
grouped.call('OrderService.cancel', 'PaymentService.refund');
grouped.call('PaymentService.charge', 'PaymentGateway.send');
grouped.call('PaymentService.charge', 'PaymentRepository.save');
grouped.call('PaymentService.refund', 'PaymentGateway.send');

// 100 methods with nested classes, recursion, a cycle between files and calls across areas.
const large = builder('src/main/java/shop');
const areas = ['Order', 'Invoice', 'Customer', 'Product', 'Shipment', 'Payment', 'Report', 'Refund'];
const statuses = ['new', 'changed', 'existing', 'new', 'deleted'];
let n = 0;
const status = () => statuses[n++ % statuses.length];
for (const a of areas) {
  large.file(`${a}Controller.java`, 'changed', [{ name: `${a}Controller`,
    methods: [[`create${a}(Request)`, status()], [`find${a}(long)`, status()], [`cancel${a}(long)`, status()]] }]);
  large.file(`${a}Service.java`, 'changed', [
    { name: `${a}Service`, methods: [[`create(${a})`, status()], ['find(long)', status()], ['cancel(long)', status()]] },
    { name: `${a}Rules`, methods: [[`validate(${a})`, status()], [`normalise(${a})`, status()]] },
  ]);
  large.file(`${a}Repository.java`, 'existing', [{ name: `${a}Repository`, kind: 'interface',
    methods: [[`save(${a})`, 'existing', 'Writes to database'], ['findById(long)', 'existing'], ['delete(long)', 'existing', 'Writes to database']] }]);
}
large.file('AuditLog.java', 'changed', [{ name: 'AuditLog', methods: [['record(String)', 'changed'], ['flush()', 'new'], ['format(String)', 'existing']] }]);
large.file('Money.java', 'new', [{ name: 'Money', kind: 'record', methods: [['plus(Money)', 'new'], ['times(int)', 'new'], ['round()', 'new']] }]);
large.file('EventPublisher.java', 'existing', [{ name: 'EventPublisher', methods: [['publish(Event)', 'existing'], ['retry(Event)', 'changed']] }]);
large.file('RetryPolicy.java', 'new', [{ name: 'RetryPolicy', methods: [['run(Runnable)', 'new'], ['shouldRetry(int)', 'new']],
  nested: [{ name: 'Backoff', methods: [['next(int)', 'new'], ['reset()', 'new']] }] }]);

areas.forEach((a, i) => {
  const next = areas[(i + 1) % areas.length];
  large.call(`${a}Controller.create${a}`, `${a}Service.create`);
  large.call(`${a}Controller.find${a}`, `${a}Service.find`);
  large.call(`${a}Controller.cancel${a}`, `${a}Service.cancel`);
  large.call(`${a}Service.create`, `${a}Rules.validate`);
  large.call(`${a}Service.create`, `${a}Repository.save`);
  large.call(`${a}Service.create`, 'EventPublisher.publish');
  large.call(`${a}Service.find`, `${a}Repository.findById`);
  large.call(`${a}Service.cancel`, `${a}Repository.delete`);
  large.call(`${a}Service.cancel`, 'AuditLog.record');
  large.call(`${a}Rules.validate`, `${a}Rules.normalise`);
  if (i % 2 === 0) large.call(`${a}Rules.normalise`, 'Money.round', 'possible');
  if (i % 3 === 0) large.call(`${a}Service.create`, `${next}Service.find`);
});
large.call('AuditLog.record', 'AuditLog.format');
large.call('AuditLog.record', 'AuditLog.flush');
large.call('AuditLog.flush', 'EventPublisher.publish');
large.call('EventPublisher.publish', 'RetryPolicy.run');
large.call('EventPublisher.retry', 'RetryPolicy.run');
large.call('RetryPolicy.run', 'RetryPolicy.shouldRetry');
large.call('RetryPolicy.run', 'Backoff.next');
large.call('RetryPolicy.run', 'EventPublisher.retry', 'possible');
large.call('Backoff.next', 'Backoff.next');
large.call('RetryPolicy.shouldRetry', 'Backoff.reset');
large.call('Money.times', 'Money.plus');
large.call('Money.plus', 'Money.round');

const out = join(import.meta.dirname, '../../src/main/resources/samples');
await writeFile(join(out, 'order-service.json'), JSON.stringify(small.model, null, 2) + '\n');
await writeFile(join(out, 'two-groups.json'), JSON.stringify(grouped.model, null, 2) + '\n');
await writeFile(join(out, 'hundred-methods.json'), JSON.stringify(large.model, null, 1) + '\n');
