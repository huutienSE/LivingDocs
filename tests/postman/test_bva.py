"""Offline trace and mutation checks. No credentials, live traffic or iteration data."""

from collections import Counter, defaultdict
from copy import deepcopy
import csv
from decimal import Decimal
import json
import re
import subprocess
import unittest
from urllib.parse import parse_qsl

if __package__:
    from . import run
else:
    import run


def table(name):
    with (run.BVA_MATRIX.parent / (name + ".csv")).open(encoding="utf-8", newline="") as source:
        return list(csv.DictReader(source))


def unique(rows, key):
    index = {row[key]: row for row in rows}
    if len(index) != len(rows) or "" in index:
        raise ValueError("Duplicate or missing " + key)
    return index


def points(axis):
    """Build expectations from the bounds, independently of Postman and the point CSV."""
    lo, hi = (Decimal(axis["Design " + k]) if axis["Design " + k] else None for k in ("min", "max"))
    step = Decimal("0.01") if axis["Type"] == "number" else Decimal(1)
    labels = defaultdict(list)
    for label, end in (("Min", lo), ("Max", hi)):
        if end is None:
            continue
        for delta in range(-2, 3):
            value = end + step * delta
            if value < 0 and axis["Unit"] not in ("Integer", "Score, step 0.01"):
                continue
            labels[value].append(label + (f"{delta:+}" if delta else ""))
    if lo is not None and hi is not None:
        for mid in {(lo + hi) // (2 * step), (lo + hi + step) // (2 * step)}:
            labels[mid * step].append("Mid")
    if axis["Field"] == "password.utf8":
        labels[56].append("Control")
    for n, (value, positions) in enumerate(sorted(labels.items()), 1):
        side = "IN"
        if lo is not None and value < lo:
            side = "LOW"
        if hi is not None and value > hi:
            side = "CAP" if axis["Input ID"] in ("079-03", "082-03") else "HIGH"
        tag = "V" if side in ("IN", "CAP") else "X"
        yield f"B-{axis['Input ID']}-{n:02}", value, " / ".join(positions), f"{tag}-{axis['Input ID']}-{side}"


def flatten(value, prefix=""):
    if isinstance(value, dict) and value:
        return {k: v for key, child in value.items()
                for k, v in flatten(child, f"{prefix}.{key}" if prefix else key).items()}
    if isinstance(value, list):
        if len(value) != 1:
            raise ValueError("Changed nested control")
        return flatten(value[0], prefix + "[]")
    return {prefix: value}


def inputs(row):
    text = row["Full request or query"]
    if text.startswith("{"):
        return flatten(json.loads(text))
    pairs = parse_qsl(text.split("?")[1], strict_parsing=True, keep_blank_values=True)
    if len(dict(pairs)) != len(pairs):
        raise ValueError("Repeated query input")
    return {k: int(v) if v != "abc" else v for k, v in pairs}


def measure(data, key):
    if key == "password.utf8":
        return len(data["password"].encode("utf-8"))
    if key not in data:
        return "omitted"
    value = data[key]
    if value is None:
        return "null"
    return len(value) if isinstance(value, str) and key not in ("page", "size") else value


class DesignTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ops = unique(table("core-functions"), "Operation")
        cls.fields = unique(table("core-inputs"), "Input ID")
        cls.bounds = unique(table("core-boundaries"), "Tag")
        cls.ep = unique(table("equivalence-partitions"), "Tag")
        cls.controls = unique(table("nominal-inputs"), "Nominal ID")
        cls.cases = unique(table("bva-test-matrix"), "Case ID")
        cls.suite = run.read(run.BVA_FILE)
        cls.http = {(b["Operation"], b["Field"], Decimal(b["Value"])): tag
                    for tag, b in cls.bounds.items() if b["Layer"] == "HTTP"}

    def test_contract_inventory(self):
        expected = []
        for path in (run.ROOT / "contracts/openapi").glob("*.yaml"):
            for line in path.read_text().splitlines():
                if re.fullmatch(r"  /.+:", line):
                    route = line.strip()[:-1]
                if re.fullmatch(r"    (get|put|post|patch|delete|head|options):", line):
                    expected.append((str(path.relative_to(run.ROOT)), line.strip()[:-1].upper(), route))
        self.assertEqual(len(expected), 158)
        self.assertCountEqual(expected, [(r["Spec"].split(":")[0], r["Method"], r["Path"])
                                         for r in self.ops.values()])
        self.assertEqual(len(self.fields), 595)
        for op, r in self.ops.items():
            for source, column in ((self.cases, "Visible HTTP"), (self.fields, "Input rows"),
                                   (self.bounds, "Boundary points")):
                self.assertEqual(sum(x["Operation"] == op for x in source.values()), int(r[column]), op)
        flows = unique(table("decision-flows"), "ID")
        self.assertEqual(list(flows), [f"FLOW-{i:02}" for i in range(1, 36)])
        self.assertTrue({"GF1", "GF2", "F-02", "F-03", "F-07", "F-08", "F-11"} <=
                        {r["Group"] for r in flows.values()})

    def test_points_and_partitions(self):
        self.assertEqual((len(self.ep), len(self.bounds), len(self.http)), (634, 2068, 453))
        count = Counter()
        for axis, r in self.fields.items():
            self.assertIn(r["Operation"], self.ops)
            self.assertCountEqual(r["Declared tags"].split(),
                                  [t for t, e in self.ep.items() if e["Axis"] == axis])
            self.assertCountEqual(r["HTTP design tags"].split(),
                                  [t for t, e in self.ep.items() if e["Axis"] == axis and e["Case IDs"]])
            if not r["Unit"]:
                self.assertEqual(r["Point count"], "0")
                continue
            computed = list(points(r))
            self.assertEqual(len(computed), int(r["Point count"]), axis)
            for tag, value, position, ep in computed:
                b = self.bounds[tag]
                self.assertEqual((Decimal(b["Value"]), b["Position"], b["EP tag"]), (value, position, ep), tag)
                for record in (b, self.ep[ep]):
                    self.assertEqual((record["Axis"], record["Operation"], record["Field"]),
                                     (axis, r["Operation"], r["Field"]))
                count[axis] += 1
        self.assertEqual((len(count), sum(count.values())), (241, 2068))

    def check_case(self, row):
        op, tc, field = row["Operation"], row["Case ID"], row["Changed field"]
        base = self.controls[row["Nominal ID"]]
        self.assertEqual(base["Operation"], op)
        self.assertEqual(row["Fixture rule"], base["Fixture rule"])
        for key in ("Method", "Path", "Handler"):
            self.assertEqual(row[key], self.ops[op][key])
        self.assertEqual(row["Actor"], self.ops[op]["Actor or guard"])
        self.assertEqual(row["Profile"], "core-default-100")
        self.assertEqual(row["Before send"], "AS-" + tc[3:] + "-INPUT")
        self.assertEqual(row["After response"], "AS-" + tc[3:] + "-RESULT")
        original, data = inputs(base), inputs(row)
        missing = object()
        changed = {key for key in original.keys() | data.keys() if original.get(key, missing) != data.get(key, missing)}
        self.assertEqual(changed, set() if row["Kind"] == "BASE" else {field}, tc)
        if row["Method"] == "GET":
            self.assertEqual(row["Full request or query"].split("?")[0], row["Path"])
        vector = json.loads(row["Value vector"])
        dims = {f for operation, f, _ in self.http if operation == op}
        self.assertEqual(vector, {k: measure(data, k) for k in dims}, tc)
        if op == "API-001":
            if row["Nominal ID"].endswith("BYTES"):
                self.assertEqual(vector["password"], 40)
                dims = {"password.utf8"}
            else:
                self.assertTrue(data["password"].isascii())
                dims = {"password"}
        else:
            self.assertEqual(json.loads(row["Fixed measurements"]),
                             {k: measure(original, k) for k in dims if k != field})
        tags = set()
        if row["Kind"] == "EP":
            shape = row["Position"]
            if shape == "MISSING":
                self.assertNotIn(field, data)
            elif shape == "CTRL":
                self.assertRegex(data[field], r"^.\x01.$")
            else:
                self.assertEqual(data[field], {"MALFORMED": "abc", "SPACE": "   ", "NULL": None}[shape])
            valid = op == "API-122" and shape == "MISSING"
            axis = next(a for a, x in self.fields.items() if x["Operation"] == op and x["Field"] == field)
            self.assertEqual(tc, f"TC-SHAPE-{axis}-{shape}")
            tags.add(("V-" if valid else "X-") + axis + "-" + shape)
        else:
            for key in dims:
                if changed and key.split(".utf8")[0] != field:
                    continue
                point = self.http.get((op, key, vector[key]))
                if point:
                    tags.add(point)
                    tags.add(self.bounds[point]["EP tag"])
                    if changed:
                        self.assertEqual(tc, "TC-BVA-" + point[2:])
                        self.assertEqual(row["Position"], self.bounds[point]["Position"])
                else:
                    self.assertFalse(changed)
                    axis = next(a for a, x in self.fields.items() if x["Operation"] == op and x["Field"] == key)
                    r = self.fields[axis]
                    self.assertLessEqual(int(r["Design min"] or 0), vector[key])
                    if r["Design max"]:
                        self.assertLessEqual(vector[key], int(r["Design max"]))
                    tags.add(f"V-{axis}-IN")
        self.assertTrue(tags)
        self.assertCountEqual(row["All target tags"].split(), tags, tc)
        bad = any(t.startswith("X-") for t in tags)
        self.assertEqual(row["Expected HTTP"], "400" if bad else "200" if row["Method"] == "GET" else "201")
        self.assertEqual(row["Expected code"] == "INVALID_REQUEST", bad)
        return tags

    def test_coverage_and_first_hits(self):
        coverage = defaultdict(list)
        vectors = set()
        self.assertEqual(len(self.controls), 25)
        self.assertEqual(Counter(r["Kind"] for r in self.cases.values()), {"BASE": 25, "OVAT": 405, "EP": 12})
        self.assertEqual({r["Nominal ID"] for r in self.cases.values() if r["Kind"] == "BASE"}, set(self.controls))
        for n, (tc, row) in enumerate(self.cases.items(), 1):
            self.assertEqual(int(row["Order"]), n)
            tags = self.check_case(row)
            self.assertCountEqual(row["New tags covered in design order"].split(), tags - coverage.keys())
            for tag in tags:
                coverage[tag].append(tc)
            vectors.add((row["Operation"], json.dumps(inputs(row), sort_keys=True)))
        self.assertEqual(len(vectors), 442)
        self.assertEqual(Counter(t[0] for t in coverage), {"V": 55, "X": 89, "B": 453})
        self.assertEqual(set(coverage), {t for t, r in (self.ep | self.bounds).items() if r["Layer"] == "HTTP"})
        for tag, r in (self.ep | self.bounds).items():
            self.assertCountEqual(coverage[tag], r["Case IDs"].split(), tag)
            self.assertEqual(len(coverage[tag]), int(r["Unique cases"]))

    def test_static_projection(self):
        suite = self.suite
        self.assertEqual(set(suite), {"info", "item", "auth"})
        self.assertEqual(suite["auth"], {"type": "noauth"})
        self.assertEqual(len(suite["item"]), 24)
        for group in suite["item"]:
            self.assertEqual(set(group), {"name", "description", "item", "event"})
            self.assertEqual([e["listen"] for e in group["event"]], ["prerequest", "test"])
            self.assertNotIn("pm.collectionVariables", json.dumps(group))
        index = run.bva_index(suite)
        ordered = sorted(self.cases, key=lambda c: self.cases[c]["Method"] != "GET")
        self.assertEqual([i["name"].split()[0] for g in suite["item"] for i in g["item"]], ordered)
        for case in self.cases:
            run.bva_selection(self.cases[case], index)

    def test_catch_design_mutations(self):
        for key, value in (("Full request or query", "/api/v1/approval-queue?page=2&size=101"),
                           ("Full request or query", "/api/v1/approval-queue?page=1&size=102"),
                           ("All target tags", "X-122-02-HIGH"), ("All target tags", "V-999-99-IN"),
                           ("Profile", "custom-50"), ("Expected HTTP", "200"), ("Before send", "")):
            row = dict(self.cases["TC-BVA-122-02-11"])
            row[key] = value
            with self.subTest(key=key), self.assertRaises(AssertionError):
                self.check_case(row)

    def test_catch_collection_mutations(self):
        tc = "TC-N-001"
        for change in ("guard", "assertion", "request", "redirect", "body", "tag", "root", "order", "origin"):
            s = deepcopy(self.suite)
            group = next(g for g in s["item"] if g["name"].startswith("API-001 "))
            item = group["item"][0]
            if change == "guard":
                group["event"][0]["script"]["exec"].clear()
            elif change == "assertion":
                group["event"][1]["script"]["exec"].pop()
            elif change == "root":
                s["event"] = group["event"]
            elif change == "order":
                group["item"].reverse()
            elif change == "origin":
                item["request"]["url"]["host"] = ["example.invalid"]
            elif change == "request":
                group["item"].pop(0)
            elif change == "redirect":
                item["protocolProfileBehavior"]["followRedirects"] = True
            elif change == "body":
                item["request"]["body"]["raw"] = "{}"
            else:
                item["name"] += " B-999-99-00"
            with self.subTest(change=change), self.assertRaises(ValueError):
                run.bva_selection(self.cases[tc], run.bva_index(s))


    def test_isolation_and_write_gate(self):
        row = self.cases["TC-N-001"]
        values = dict(bvaIsolated="true", bvaOperation=row["Operation"], bvaCase=row["Case ID"],
                      bvaActor=row["Actor"], bvaProfile="core-default-100", bvaSha="a" * 40,
                      bvaOrigin="http://127.0.0.1:50001", bvaFixture="b" * 32, bvaFreshWrite=row["Case ID"])
        run.check_bva_fixture(row, values, True)
        with self.assertRaises(ValueError):
            run.check_bva_fixture(row, values, False)
        for key, bad in (("bvaActor", "Manager"), ("bvaFreshWrite", "true"), ("bvaIsolated", "false"),
                         ("bvaProfile", "custom-50"), ("bvaCase", "*"), ("bvaLockedOrigin", "override"),
                         ("bvaOrigin", "http://127.0.0.1:8080"), ("bvaOrigin", "http://127.0.0.1:50001/"),
                         ("bvaOrigin", "http://127.0.0.1:50001@outside.example")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                run.check_bva_fixture(row, {**values, key: bad}, True)
        row = self.cases["TC-N-122"]
        values.pop("bvaFreshWrite")
        values.update(bvaActor=row["Actor"], bvaOperation=row["Operation"], bvaCase=row["Case ID"],
                      bvaToken="test.only.fixture", bvaOrderedIds=json.dumps([str(i) for i in range(103)]))
        run.check_bva_fixture(row, values, False)
        for bad in ("[]", '["duplicate","duplicate"]'):
            with self.assertRaises(ValueError):
                run.check_bva_fixture(row, dict(values, bvaOrderedIds=bad), False)

    def test_partial_or_skipped_attempt_earns_no_credit(self):
        row = self.cases["TC-BVA-122-02-11"]
        checks = [[row["Before send"], "PASS"], [row["After response"], "PASS"]]
        trial = dict(name=row["Case ID"], assertions=checks, status=400)
        report = dict(requests=1, failures=0, attempts=[trial])
        self.assertEqual(run.bva_outcome(row, report)["passedTags"], row["All target tags"].split())
        for bad in (dict(requests=0), dict(failures=1), dict(attempts=[]), dict(attempts=[trial] * 2),
                    dict(attempts=[dict(trial, name="another")]), dict(attempts=[dict(trial, status=401)]),
                    dict(attempts=[dict(trial, assertions=checks[:1])]),
                    dict(attempts=[dict(trial, assertions=[checks[0], [row["After response"], "SKIPPED"]])])):
            result = run.bva_outcome(row, report | bad)
            self.assertNotEqual(result["status"], "PASS")
            self.assertFalse(result["passedTags"])

    def test_postman_hooks_offline(self):
        # Execute the actual hooks with an in-memory Postman API surface. No HTTP client.
        script = r"""
const assert = require('node:assert/strict');
const suite = JSON.parse(require('node:fs').readFileSync(0, 'utf8'));
const hooks = new Map(), refs = new Map();
for (const group of suite.item) {
    const scripts = group.event.map(e => new Function('pm', 'console', e.script.exec.join('\n')));
    for (const [key,ref] of Object.entries(group.refs)) {
        hooks.set(key,scripts);
        refs.set(key,ref);
    }
}
const id = '12345678-1234-1234-1234-123456789abc';
const ids = Array.from({length:103}, (_,i) => 'Q' + (i+1));
function simulate(item, override={}, bad=false, local=new Map()) {
    const tc = item.name.split(' ')[0], ref = refs.get(tc), req = item.request;
    const [before,after] = hooks.get(tc);
    const env = {bvaOperation:ref.op,bvaActor:ref.actor,bvaCase:tc,bvaIsolated:'true',
        bvaSha:'a'.repeat(40),bvaFixture:'b'.repeat(32),bvaProfile:'core-default-100',
        bvaOrigin:'http://127.0.0.1:50001',bvaToken:'test.only.fixture',bvaFreshWrite:tc,
        bvaOrderedIds:JSON.stringify(ids), ...override};
    const headers = new Map(req.header.map(h => [h.key,h.value]));
    const seen = [];
    if (env.bvaMode) {
        delete env.bvaCase;
        env[ref.token]='test.only.fixture';
        env['ids_'+ref.op]=JSON.stringify(ids);
    }
    const pm = {
        environment:{get:k => env[k] || (k.endsWith('Id') ? id : undefined)},
        info:{requestName:item.name},
        execution:{skipRequest(){throw Error('blocked')}},
        request:{...req, url:req.url.raw, headers},
        test:(name,fn) => {seen.push(name);fn()},
        expect:value => {
            const x = {eql:v => assert.deepEqual(value,v), match:r => assert.match(value,r),
                a:kind => {assert.equal(typeof value,kind);return x}, property:k => assert.ok(k in value)};
            x.to=x.be=x.and=x.have=x;
            x.not={match:r=>assert.doesNotMatch(value,r),have:{property:k=>assert.ok(!(k in value))}};
            x.not.to=x.not;
            Object.defineProperty(x.not,'empty',{get(){assert.ok(value.length)}});
            return x;
        }
    };
    pm.variables = {get:k => local.get(k) || pm.environment.get(k),set:(k,v)=>local.set(k,v),
        replaceIn:s => s.replace(/{{(\w+)}}/g, (_,k)=>pm.variables.get(k))};
    before(pm, {error:msg=>assert.match(msg,/^BVA BLOCK TC-N-[A-Z0-9-]+ [A-Z_]+$/)});
    assert.equal(local.get('bvaVerified'),tc);
    const response = {code:ref.code,message:'OK',data:{}};
    const d = response.data;
    if (ref.status === 400) {
        delete response.data;
        Object.assign(response,{type:'about:blank',title:'Invalid',detail:'test',instance:id,correlationId:id,status:400});
        if (bad) response.code='WRONG';
    } else if (ref.method === 'POST') {
        if (ref.op !== 'API-001') Object.assign(d,JSON.parse(pm.variables.replaceIn(req.body.raw)),
            {status:'ACTIVE',scopeType:'WORKSPACE',scopeRef:id,workspaceId:id,versionId:id,versionNo:1});
        d[ref.id]=bad?'wrong':id;
    } else {
        const q = new URL(pm.variables.replaceIn(req.url.raw)).searchParams;
        const page=Number(q.get('page') || 0), size=Math.min(Number(q.get('size') || 20),100);
        const items=ids.slice(page*size,(page+1)*size).map(k => ({[ref.id]:k,tenantId:ref.id==='tenantId'?k:id,repositoryId:id}));
        if (bad) items[0][ref.id]='out-of-scope';
        Object.assign(d,{page,size,totalCount:103,totalElements:103,totalPages:Math.ceil(103/size),
            nextCursor:'opaque',documentId:id,versionId:id,items,evidence:items});
    }
    pm.response={code:ref.status,json:()=>response,text:()=>JSON.stringify(response),
        headers:{get:k=>k==='ETag'?'etag':ref.status===400?'application/problem+json':'application/json'}};
    after(pm);
    const mode=env.bvaMode||'SINGLE';
    assert.deepEqual(seen,[ref.input,ref.result,['BVA',tc,mode,env.bvaSha,env.bvaFixture,
        mode==='REGRESSION'?env.bvaRunKey:'-'].join('|')]);
    return pm.variables.replaceIn(req.body?.raw ?? '');
}
for (const group of suite.item) for (const item of group.item) {
    simulate(item);
    assert.throws(()=>simulate(item,{bvaIsolated:'false'}), /blocked/);
    assert.throws(()=>simulate(item,{},true),assert.AssertionError);
}
const batch={bvaMode:'REGRESSION',bvaRunKey:'abcd1234',bvaWriteConsent:'DISPOSABLE_ONLY'};
const created = new Set();
for (const group of suite.item) {
    const state = new Map();
    for (const item of group.item) {
        const raw = simulate(item,batch,false,state);
        const ref = refs.get(item.name.split(' ')[0]);
        if (ref.status===201) {
            const body=JSON.parse(raw);
            const key=ref.op+'-'+(body.email||body.name||state.get('bvaTrialKey'));
            assert.ok(!created.has(key));
            created.add(key);
        }
        assert.throws(()=>simulate(item,batch,false,state),/blocked/);
    }
}
assert.equal(created.size,83);
const write = suite.item.find(g=>g.name.startsWith('API-001 ')).item[0];
assert.throws(()=>simulate(write,{bvaFreshWrite:'wrong'}),/blocked/);
assert.throws(()=>simulate(write,{...batch,bvaWriteConsent:''}),/blocked/);
assert.throws(()=>simulate(write,{...batch,bvaMode:'READ'}),/blocked/);
const read = suite.item.find(g=>g.name.startsWith('API-122 ')).item[0];
for (const body of [{},{mode:'raw',raw:''}]) {
    simulate({...read,request:{...read.request,body}}, {...batch,bvaOrigin:'http://127.0.0.1:54999'});
}
for (const body of [{mode:'raw',raw:'unexpected'},{mode:'file'}, {formdata:[{}]}]) {
    assert.throws(()=>simulate({...read,request:{...read.request,body}},batch),/blocked/);
}
for (const key of ['bvaOrigin','managerToken']) {
    assert.throws(()=>simulate(read,batch,false,new Map([[key,'shadowed']])),/blocked/);
}
const variant = suite.item.find(g=>g.name.startsWith('API-122 ')).item[1];
assert.throws(()=>simulate(variant,batch),/blocked/);
assert.throws(()=>simulate(read,{bvaOrigin:'http://127.0.0.1:8080'}),/blocked/);
read.request.url.raw=read.request.url.raw.replace('page=1','page=2');
assert.throws(()=>simulate(read),/blocked/);
"""
        suite = deepcopy(self.suite)
        for folder in suite["item"]:
            folder["refs"] = run.bva_refs(folder)
        proc = subprocess.run(["node", "-e", script], input=json.dumps(suite), text=True,
                              capture_output=True, timeout=30)
        self.assertEqual(proc.returncode, 0, proc.stderr)


if __name__ == "__main__":
    unittest.main()
