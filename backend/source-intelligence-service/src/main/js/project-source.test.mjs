import assert from "node:assert/strict";
import test from "node:test";
import { compareSources } from "./project-source.mjs";

const BASE = "1".repeat(40);
const HEAD = "2".repeat(40);

function comparison(before, after, paths = [...new Set([...Object.keys(before), ...Object.keys(after)])]) {
  return { base: { sha: BASE, files: before }, head: { sha: HEAD, files: after }, paths };
}

test("projects changes and pinned ranges for a non-AESP invoice JSX fixture", async () => {
  const file = "src/InvoicePanel.jsx";
  const module = "src/billing/index.js";
  const implementation = "src/billing/math.js";
  const shared = {
    [module]: 'export { subtotal } from "./math.js";',
    [implementation]: "export function subtotal(invoice) { return invoice.amount; }",
  };
  const before = [
    'import { subtotal } from "./billing";',
    "function oldRate() { return 3; }",
    "export function InvoicePanel({ invoice }) {",
    "  if (!invoice) return null;",
    "  const amount = subtotal(invoice);",
    "  return <output onClick={() => report(amount)}>{amount}</output>;",
    "}",
  ].join("\n");
  const after = [
    'import { subtotal } from "./billing";',
    "function formatAmount(amount) { return amount + 1; }",
    "export function InvoicePanel({ invoice }) {",
    "  if (!invoice || invoice.closed) return null;",
    "  const amount = formatAmount(subtotal(invoice));",
    "  return <output onClick={() => report(amount)}>{amount}</output>;",
    "}",
  ].join("\n");
  const result = await compareSources(comparison({ ...shared, [file]: before }, { ...shared, [file]: after }, [file]));
  assert.equal(result.structuralStatus, "COMPLETE");
  assert.equal(result.referenceStatus, "INCOMPLETE");
  const row = result.files[0];
  assert.equal(row.classification, "PRODUCTION");
  const changes = row.changes;
  assert.ok(changes.some(({ change, before }) => change === "REMOVED" && before.kind === "FUNCTION"
    && before.symbol === "oldRate"));
  assert.ok(changes.some(({ change, after }) => change === "ADDED" && after.kind === "FUNCTION"
    && after.symbol === "formatAmount"));
  assert.ok(changes.some(({ change, after }) => change === "MODIFIED" && after.kind === "FUNCTION"
    && after.symbol === "InvoicePanel"));
  assert.ok(changes.some(({ change, after }) => change === "MODIFIED" && after.kind === "COMPONENT"));
  const control = changes.find(({ change, after }) => change === "MODIFIED" && after.kind === "CONTROL_FLOW"
    && after.details.nodeType === "IfStatement");
  assert.ok(control);
  assert.equal(control.before.evidence.startLine, 4);
  assert.equal(control.after.evidence.startLine, 4);
  assert.notEqual(control.before.details.predicateFingerprint, control.after.details.predicateFingerprint);
  const call = row.after.facts.find((fact) => fact.kind === "CALL" && fact.details.target === "subtotal");
  assert.deepEqual(call.evidence, {
    sha: HEAD, path: file, symbol: "InvoicePanel.subtotal", startLine: 5, startColumn: 31, endLine: 5, endColumn: 48,
  });
  assert.deepEqual(call.details.reference.declaration, {
    sha: HEAD, path: implementation, symbol: "subtotal", startLine: 1, startColumn: 8, endLine: 1, endColumn: 61,
  });
  assert.ok(row.after.facts.some((fact) => fact.kind === "JSX_EVENT" && fact.details.event === "onClick"));
  assert.ok(row.after.facts.some((fact) => fact.kind === "IMPORT" && fact.details.specifier === "./billing"));
});

test("compares explicit added and removed files and distinguishes test source", async () => {
  const added = "src/widget.js";
  const removed = "src/old.jsx";
  const suite = "src/__tests__/widget.spec.js";
  const result = await compareSources(comparison(
    { [added]: null, [removed]: "export function Old() { return <span/>; }", [suite]: null },
    { [added]: "export const enabled = () => true;", [removed]: null, [suite]: "function sample() { return 1; }" },
  ));
  assert.equal(result.status, "COMPLETE");
  const rows = new Map(result.files.map((file) => [file.path, file]));
  assert.equal(rows.get(added).before.state, "ABSENT");
  assert.equal(rows.get(added).changes.find((item) => item.after?.kind === "FUNCTION").change, "ADDED");
  assert.equal(rows.get(removed).after.state, "ABSENT");
  assert.equal(rows.get(removed).changes.find((item) => item.before?.kind === "COMPONENT").change, "REMOVED");
  assert.equal(rows.get(suite).classification, "TEST");
  assert.equal(rows.get(added).classification, "PRODUCTION");
});

test("detects a changed import and target when the call expression itself stays the same", async () => {
  const path = "src/entry.js";
  const targetA = "src/first.js";
  const targetB = "src/second.js";
  const utility = "export function read() { return 1; }";
  const base = { [path]: 'import { read } from "./first.js"; export function run() { return read(); }', [targetA]: utility };
  const head = { [path]: 'import { read } from "./second.js"; export function run() { return read(); }', [targetB]: utility };
  const result = await compareSources(comparison(base, head, [path]));
  assert.equal(result.status, "COMPLETE");
  const call = result.files[0].changes.find(({ before }) => before?.kind === "CALL");
  assert.equal(call.change, "MODIFIED");
  assert.equal(call.before.details.reference.declaration.path, targetA);
  assert.equal(call.after.details.reference.declaration.path, targetB);
  assert.ok(result.files[0].changes.some(({ change, after }) => change === "ADDED" && after.kind === "IMPORT"));
});

test("does not execute source or claim dynamically resolved or shadowed call targets", async () => {
  const path = "src/application.js";
  const support = "src/store.js";
  const source = [
    'import { read } from "./store.js";',
    'throw new Error("This source must never run");',
    'eval("throw Error(1)");',
    'import("./store.js");',
    "export function run(read, handlers, key) { return [read(), handlers[key]()]; }",
  ].join("\n");
  const result = await compareSources(comparison({ [path]: null }, {
    [path]: source, [support]: "export function read() { return 1; }",
  }, [path]));
  assert.equal(result.status, "INCOMPLETE");
  assert.equal(result.structuralStatus, "COMPLETE");
  assert.equal(result.referenceStatus, "INCOMPLETE");
  const references = result.files[0].after.facts.map((fact) => fact.details.reference?.reason);
  for (const reason of ["RUNTIME_BINDING_NOT_RESOLVED", "DYNAMIC_IMPORT", "POSSIBLY_SHADOWED_IMPORT", "DYNAMIC_REFERENCE"]) {
    assert.ok(references.includes(reason), reason);
  }
});

test("links an inline JSX handler to a lexical declaration without resolving a shadowed parameter", async () => {
  const path = "src/Notice.jsx";
  const source = [
    "function shadow(shadow) { return shadow(); }",
    "export function Notice() {",
    "  const acknowledge = () => true;",
    "  return <button onClick={() => acknowledge()}/>;",
    "}",
  ].join("\n");
  const result = await compareSources(comparison({ [path]: null }, { [path]: source }));
  const facts = result.files[0].after.facts;
  const call = facts.find((fact) => fact.kind === "CALL" && fact.details.target === "acknowledge");
  assert.ok(call.symbol.startsWith("Notice.button.onClick."));
  assert.equal(call.details.reference.declaration.symbol, "Notice.acknowledge");
  assert.equal(call.details.reference.declaration.startLine, 3);
  assert.equal(facts.find((fact) => fact.kind === "CALL" && fact.details.target === "shadow")
    .details.reference.status, "SYNTAX_ONLY");
  assert.deepEqual(facts.filter((fact) => fact.kind === "COMPONENT").map((fact) => fact.symbol), ["Notice"]);
});

test("does not infer the absence of a missing blob or fabricate changes from an invalid AST", async () => {
  const missing = "src/missing.js";
  const invalid = "src/invalid.jsx";
  const result = await compareSources(comparison({ [invalid]: null }, {
    [missing]: "export const valid = true;", [invalid]: "export const broken = <div>;",
  }));
  assert.equal(result.structuralStatus, "INCOMPLETE");
  const rows = new Map(result.files.map((file) => [file.path, file]));
  assert.equal(rows.get(missing).before.reason, "SNAPSHOT_FILE_MISSING");
  assert.equal(rows.get(invalid).after.reason, "PARSE_ERROR");
  assert.deepEqual(rows.get(missing).changes, []);
  assert.deepEqual(rows.get(invalid).changes, []);
  assert.deepEqual((await compareSources({ ...comparison({}, {}, ["src/app.js"]), base: { sha: "bad", files: {} } }))
    .diagnostics, [{ code: "INVALID_SNAPSHOT" }]);
});

test("fails closed for ambiguous modules and multiple unmatched call occurrences", async () => {
  const path = "src/run.js";
  const shared = {
    "src/utility.js": "export function tick(x) { return x; }",
    "src/utility/index.js": "export function tick(x) { return x * 2; }",
  };
  const before = 'import { tick } from "./utility"; function run() { tick(1); tick(2); }';
  const after = 'import { tick } from "./utility"; function run() { tick(3); tick(4); }';
  const result = await compareSources(comparison({ ...shared, [path]: before }, { ...shared, [path]: after }, [path]));
  assert.equal(result.status, "INCOMPLETE");
  const row = result.files[0];
  assert.ok(row.after.facts.some((fact) => fact.details.reference?.reason === "AMBIGUOUS_MODULE"));
  assert.ok(row.changes.some((item) => item.change === "AMBIGUOUS" && item.before[0].kind === "CALL"));
  assert.ok(row.diagnostics.some(({ code }) => code === "AMBIGUOUS_FACT_MATCH"));
});

test("reports an ambiguous change when only the count of identical calls changes", async () => {
  const path = "src/run.js";
  const before = "function tick() {}\nfunction run() {\n  tick();\n  tick();\n}";
  const after = "function tick() {}\nfunction run() {\n  tick();\n}";
  const result = await compareSources(comparison({ [path]: before }, { [path]: after }));
  const row = result.files[0];
  const change = row.changes.find((item) => item.change === "AMBIGUOUS");
  assert.equal(row.structuralStatus, "INCOMPLETE");
  assert.deepEqual(change.before.map((fact) => fact.evidence.startLine), [3, 4]);
  assert.equal(change.after.length, 1);
  assert.ok(row.changes.every((item) => item.change !== "REMOVED"));
});

test("matches repeated calls by assignment binding and control flow by unique predicates and branches", async () => {
  const path = "src/quote.js";
  const before = [
    "function register(x) { return [x, x]; }",
    "export function quote(amount, invalid, pending) {",
    "  const [total] = register(0);",
    "  const [discount] = register(0);",
    "  if (invalid) { return null; }",
    "  if (pending) { return total; }",
    "  return discount;",
    "}",
  ].join("\n");
  const after = [
    "function register(x) { return [x, x]; }",
    "export function quote(amount, invalid, pending) {",
    "  const [discount] = register(1);",
    "  const [tax] = register(0);",
    "  const [total] = register(0);",
    "  if (invalid) { return false; }",
    "  if (pending) { return total + tax; }",
    "  if (amount) { return amount; }",
    "  return discount;",
    "}",
  ].join("\n");
  const result = await compareSources(comparison({ [path]: before }, { [path]: after }));
  const row = result.files[0];
  assert.equal(row.structuralStatus, "COMPLETE");
  const calls = row.changes.filter(({ before, after }) => (before ?? after).kind === "CALL");
  assert.equal(calls.length, 2);
  const changedCall = calls.find(({ change }) => change === "MODIFIED");
  assert.equal(changedCall.before.evidence.startLine, 4);
  assert.equal(changedCall.after.evidence.startLine, 3);
  assert.equal(calls.find(({ change }) => change === "ADDED").after.evidence.startLine, 4);
  const conditions = row.changes.filter(({ after }) => after?.details.nodeType === "IfStatement");
  assert.equal(conditions.filter(({ change }) => change === "MODIFIED").length, 2);
  assert.equal(conditions.filter(({ change }) => change === "ADDED").length, 1);
  assert.ok(row.changes.some(({ change, before, after }) => change === "MODIFIED"
    && after.details.nodeType === "ReturnStatement" && before.evidence.startLine === 5 && after.evidence.startLine === 6));
});

test("rejects path traversal and bounds file size and parser wall time", async () => {
  const path = "src/larger.js";
  const traversal = await compareSources(comparison({}, {}, ["../outside.js"]));
  assert.deepEqual(traversal.diagnostics, [{ code: "INVALID_PATH_SCOPE" }]);
  const tooLarge = await compareSources(comparison({ [path]: null }, { [path]: "a".repeat(128 * 1024 + 1) }));
  assert.deepEqual(tooLarge.diagnostics, [{ code: "SOURCE_BUDGET_EXCEEDED" }]);
  const timedOut = await compareSources(comparison({ [path]: null }, { [path]: "void 0;\n".repeat(3_000) }), { timeoutMs: 1 });
  assert.deepEqual(timedOut.diagnostics, [{ code: "TIME_BUDGET_EXCEEDED" }]);
});

test("an unrelated handler and an unbound state setter cannot establish a flow", async () => {
  const path = "pages/Basket.jsx";
  const src = `import { useEffect, useState } from "react";
    export function Basket({ fetchItems }) {
      const [items, setItems] = useState(null);
      useEffect(() => { const read = async () => {
        const response = await fetchItems();
        setItems(response.data ?? null);
      }; read(); }, []);
      return <button onClick={() => fetchItems()}>Refresh</button>;
    }`;
  const result = await compareSources(comparison({[path]: null}, {[path]: src}));
  assert.equal(result.files[0].after.state, "PRESENT");
  assert.equal(result.files[0].flow, undefined);
});
