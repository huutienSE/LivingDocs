// Kịch bản demo S3-DEMO01 (runbook §6). Mọi kết quả đến từ HTTP response thật của Gateway.
// Nguyên tắc: case bị từ chối PHẢI readback — status 403 một mình không đủ bằng chứng
// (LD-SPR3-GUIDE-001 §6.2). Bằng chứng "không mutate" = ETag/state không đổi trước-sau.
import { execSync } from 'node:child_process';
import { B } from './lib/contract.mjs';
import { Blocked } from './lib/evidence.mjs';
import { findKey, items, sleep } from './lib/client.mjs';
import { headSha, pushMarkerCommit, branchExists } from './lib/source.mjs';

class Defect extends Error {}
const TERMINAL = ['COMPLETED', 'SUCCEEDED', 'FAILED', 'REJECTED', 'CANCELLED'];
const redactUrl = (u) => (u ?? '').replace(/\/\/[^@/]+@/, '//***@');

// ---------- helpers ----------
async function tokenFor(S, key) {
  if (S.tokens[key]) return S.tokens[key];
  const u = S.fx.users[key];
  if (!u) throw new Blocked(`fixture thiếu user "${key}" — chạy seed trước`);
  const r = await S.api.call(`login ${key}`, 'POST', '/api/v1/auth/login', { body: B.login(u.email, u.password) });
  if (r.status !== 200 || !r.body?.accessToken) throw new Defect(`login ${key}: HTTP ${r.status} ${r.problem?.code ?? r.networkError ?? ''}`);
  return (S.tokens[key] = r.body.accessToken);
}
const expect = (r, ok, what) => {
  if (!ok.includes(r.status)) throw new Defect(`${what}: mong đợi HTTP ${ok.join('/')}, nhận ${r.status} ${r.problem?.code ?? r.networkError ?? ''}`);
  return r;
};
const need = (x, msg) => { if (!x) throw new Blocked(msg); return x; };
const getVersion = async (S, key, versionId) =>
  S.api.call(`GET version`, 'GET', `/api/v1/document-versions/${versionId}`, { token: await tokenFor(S, key) });
const stateOf = (b) => `${b?.state}${b?.reviewStage ? '/' + b.reviewStage : ''}`;

async function mutate(S, label, key, path, body, etag) {
  return S.api.call(label, 'POST', path, { token: await tokenFor(S, key), body, etag, idem: true });
}
async function liveHead(S) {
  need(S.cfg.sourceRepoUrl, 'DEMO_SOURCE_REPO_URL chưa đặt — không đọc được head SHA của repo nguồn');
  return headSha(S.cfg.sourceRepoUrl, S.cfg.branch);
}

async function draft(S, authorKey, title) {
  const tok = await tokenFor(S, authorKey);
  const r = expect(await S.api.call('create document/draft', 'POST', `/api/v1/workspaces/${S.fx.workspaceId}/documents`,
    { token: tok, body: B.documentCreate(S.fx.collectionId, title, `# ${title}\n\nNội dung demo.\n`), idem: true }), [200, 201], 'tạo Draft');
  const documentId = r.body?.documentId ?? r.body?.id;
  let versionId = r.body?.versionId ?? r.body?.currentVersion?.versionId ?? r.body?.currentVersionId;
  if (!versionId && documentId) {
    const v = expect(await S.api.call('create version', 'POST', `/api/v1/documents/${documentId}/versions`,
      { token: tok, body: B.documentCreate(S.fx.collectionId, title, `# ${title}\n`), idem: true }), [200, 201], 'tạo version');
    versionId = v.body?.versionId ?? v.body?.id;
  }
  if (!versionId) throw new Defect('response tạo Draft không có versionId');
  const g = expect(await getVersion(S, authorKey, versionId), [200], 'GET version');
  return { documentId: g.body?.documentId ?? documentId, versionId, view: g.body, etag: g.etag, author: authorKey };
}

async function advanceToManagerApproval(S, v, staffKey = 'staff') {
  const s = expect(await mutate(S, 'submit for staff review', v.author, `/api/v1/document-versions/${v.versionId}/submit`, B.submit(), v.etag), [200], 'submit');
  if (s.body?.state !== 'IN_REVIEW' || s.body?.reviewStage !== 'STAFF_REVIEW') throw new Defect(`sau submit: state=${stateOf(s.body)}, mong đợi IN_REVIEW/STAFF_REVIEW`);
  const etag1 = s.etag ?? (await getVersion(S, v.author, v.versionId)).etag;
  const p = expect(await mutate(S, 'staff PASS', staffKey, `/api/v1/document-versions/${v.versionId}/staff-decisions`, B.staffDecision('PASS', 'Khớp mã nguồn và template'), etag1), [200], 'staff PASS');
  if (p.body?.state !== 'IN_REVIEW' || p.body?.reviewStage !== 'MANAGER_APPROVAL') throw new Defect(`sau Staff PASS: state=${stateOf(p.body)}, mong đợi IN_REVIEW/MANAGER_APPROVAL`);
  v.etag = p.etag ?? (await getVersion(S, v.author, v.versionId)).etag;
  v.view = p.body;
  return v;
}

async function finalApprove(S, key, v, etag) {
  let ref;
  const ev = await S.api.call('GET evidence', 'GET', `/api/v1/document-versions/${v.versionId}/evidence`, { token: await tokenFor(S, key) });
  if (ev.status === 200) ref = findKey(ev.body, 'evidenceRef') ?? items(ev.body)[0]?.id;
  return mutate(S, 'manager FINAL_APPROVE', key, `/api/v1/document-versions/${v.versionId}/manager-decisions`,
    B.managerDecision('FINAL_APPROVE', 'Reviewed against source evidence', ref), etag ?? v.etag);
}

// Client lấy sourceValidationReference: contract chỉ nói "do S02 phát" (LD-API-001 §4.3).
async function obtainReceipt(S, key, versionId) {
  S.ev.assume('Cách client lấy sourceValidationReference: POST /revalidations → theo JobAccepted.statusUrl → đọc validationId trong job (LD-API-001 §4.3 không nêu API client dùng)');
  const tok = await tokenFor(S, key);
  const r = await S.api.call('revalidation request', 'POST', `/api/v1/document-versions/${versionId}/revalidations`,
    { token: tok, body: B.revalidation(), idem: true });
  if (![200, 202].includes(r.status)) return { res: r, error: `HTTP ${r.status} ${r.problem?.code ?? ''}` };
  let job = r.body, validationId = findKey(job, 'validationId');
  const url = job?.statusUrl;
  for (let i = 0; i < 20 && !validationId && url; i++) {
    const j = await S.api.call('revalidation job status', 'GET', url, { token: tok });
    job = j.body; validationId = findKey(job, 'validationId');
    if (TERMINAL.includes(String(findKey(job, 'status') ?? '').toUpperCase())) break;
    await sleep(1000);
  }
  return { res: r, job, validationId };
}

async function test(S, id, title, expected, fn) {
  const t = S.ev.test(id, title, expected);
  try { await fn(t); }
  catch (e) {
    if (e instanceof Blocked) t.blocked(e.message);
    else if (e instanceof Defect) t.fail(e.message);
    else t.fail(`exception: ${e.message}`);
  }
  if (!t.done) t.blocked('thân test không đưa ra kết luận');
  return t;
}

const blockedCodes = [409, 422];
const denied = [401, 403, 404];

// ---------- Kịch bản A — Positive end-to-end ----------
export async function scenarioA(S) {
  console.log('\n== Kịch bản A — Positive end-to-end');
  const c = S.ctx;
  await test(S, 'S3-DEMO-A1', 'Dev login, tạo Draft V1 bind source SHA', '200/201; state=DRAFT; sourceBinding.headSha có giá trị (= S0 nếu cấu hình repo)', async (t) => {
    c.V1 = await draft(S, 'dev', 'V1 — Demo tài liệu');
    const sha = c.V1.view?.sourceBinding?.headSha;
    if (c.V1.view?.state !== 'DRAFT') throw new Defect(`state=${stateOf(c.V1.view)}`);
    if (!sha) { t.note('version KHÔNG có sourceBinding.headSha → kịch bản C không có nghĩa'); S.noBinding = true; return t.fail('Draft không có sourceBinding.headSha'); }
    if (S.cfg.sourceRepoUrl) {
      c.S0 = await liveHead(S); S.ev.meta.S0 = c.S0;
      return t.check(sha === c.S0, `binding=${sha.slice(0, 8)} live=${c.S0.slice(0, 8)}`);
    }
    t.note('DEMO_SOURCE_REPO_URL chưa đặt: không đối chiếu được với head thật');
    t.pass(`DRAFT, binding=${sha.slice(0, 8)}`);
  });

  await test(S, 'S3-DEMO-A2', 'Dev submit V1 cho Staff Review', '200; state=IN_REVIEW/STAFF_REVIEW', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    const s = expect(await mutate(S, 'submit', v.author, `/api/v1/document-versions/${v.versionId}/submit`, B.submit(), v.etag), [200], 'submit');
    v.etag = s.etag ?? (await getVersion(S, v.author, v.versionId)).etag;
    t.check(stateOf(s.body) === 'IN_REVIEW/STAFF_REVIEW', `state=${stateOf(s.body)}`);
  });

  await test(S, 'S3-DEMO-A3', 'Staff thấy V1 trong review queue và PASS', 'queue chứa V1; PASS → IN_REVIEW/MANAGER_APPROVAL; review-history có bản ghi', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    const q = expect(await S.api.call('review queue', 'GET', '/api/v1/review-queue', { token: await tokenFor(S, 'staff') }), [200], 'review-queue');
    if (!JSON.stringify(q.body).includes(v.versionId)) throw new Defect('V1 không có trong review-queue của Staff');
    const p = expect(await mutate(S, 'staff PASS', 'staff', `/api/v1/document-versions/${v.versionId}/staff-decisions`, B.staffDecision('PASS', 'OK'), v.etag), [200], 'staff PASS');
    v.etag = p.etag ?? (await getVersion(S, 'staff', v.versionId)).etag;
    const h = expect(await S.api.call('review history', 'GET', `/api/v1/document-versions/${v.versionId}/review-history`, { token: await tokenFor(S, 'staff') }), [200], 'review-history');
    t.check(stateOf(p.body) === 'IN_REVIEW/MANAGER_APPROVAL' && JSON.stringify(h.body).length > 5, `state=${stateOf(p.body)}, history≠rỗng`);
  });

  await test(S, 'S3-DEMO-A4', 'Manager độc lập Final Approve', 'queue chứa V1; 200; state=APPROVED; approval-history có decision', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    const q = expect(await S.api.call('approval queue', 'GET', '/api/v1/approval-queue', { token: await tokenFor(S, 'mgrIndep') }), [200], 'approval-queue');
    if (!JSON.stringify(q.body).includes(v.versionId)) throw new Defect('V1 không có trong approval-queue của Manager');
    const a = expect(await finalApprove(S, 'mgrIndep', v), [200], 'FINAL_APPROVE');
    v.etag = a.etag ?? (await getVersion(S, 'mgrIndep', v.versionId)).etag;
    const h = expect(await S.api.call('approval history', 'GET', `/api/v1/document-versions/${v.versionId}/approval-history`, { token: await tokenFor(S, 'mgrIndep') }), [200], 'approval-history');
    const sha = v.view?.sourceBinding?.headSha;
    if (sha && !JSON.stringify(h.body).includes(sha)) t.note('approval-history chưa chứa Source Commit SHA (LD-DEC-029 §9 yêu cầu)');
    t.check(a.body?.state === 'APPROVED' && JSON.stringify(h.body).length > 5, `state=${stateOf(a.body)}`);
  });

  await test(S, 'S3-DEMO-A5', 'Source Check (S02) + Publish', 'receipt hợp lệ từ S02; publish 200; state=PUBLISHED', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    const rc = await obtainReceipt(S, 'mgrIndep', v.versionId);
    if (!rc.validationId) throw new Blocked(`không lấy được sourceValidationReference (${rc.error ?? 'job không trả validationId'}) — khoảng trống contract, xem report mục "suy ra"`);
    const cur = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET version');
    const p = expect(await mutate(S, 'publish', 'mgrIndep', `/api/v1/document-versions/${v.versionId}/publish`,
      B.publish(rc.validationId, cur.body?.revision), cur.etag), [200], 'publish');
    v.etag = p.etag ?? (await getVersion(S, 'mgrIndep', v.versionId)).etag;
    t.check(p.body?.state === 'PUBLISHED', `state=${stateOf(p.body)}`);
  });

  await test(S, 'S3-DEMO-A6', 'Controlled Git Export lên GitHub (branch + PR)', 'export tạo ExportOperation; có branch/PR/commit; (nếu repo cấu hình) branch tồn tại trên GitHub', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    need(S.fx.repositoryConnectionId, 'DEMO_REPOSITORY_CONNECTION_ID chưa đặt — chưa có Repository Connection');
    const cur = await getVersion(S, 'mgrIndep', v.versionId);
    if (cur.body?.state !== 'PUBLISHED') throw new Blocked('V1 chưa PUBLISHED (A5)');
    const e = expect(await mutate(S, 'export', 'mgrIndep', `/api/v1/document-versions/${v.versionId}/exports`,
      B.exportRequest(v.versionId, S.fx.repositoryConnectionId), undefined), [200, 201, 202], 'export');
    const opId = findKey(e.body, 'operationId') ?? findKey(e.body, 'id');
    let op = e.body;
    for (let i = 0; i < 30; i++) {
      const st = String(findKey(op, 'status') ?? '').toUpperCase();
      if (['SUCCEEDED', 'COMPLETED', 'FAILED'].includes(st)) break;
      await sleep(2000);
      const l = await S.api.call('export status', 'GET', `/api/v1/document-versions/${v.versionId}/exports`, { token: await tokenFor(S, 'mgrIndep') });
      op = items(l.body).find((x) => (x.operationId ?? x.id) === opId) ?? items(l.body)[0] ?? op;
    }
    const st = String(findKey(op, 'status') ?? '').toUpperCase();
    const branch = findKey(op, 'branchName') ?? findKey(op, 'branch');
    const pr = findKey(op, 'pullRequestUrl') ?? findKey(op, 'prUrl');
    const commit = findKey(op, 'commitSha') ?? findKey(op, 'gitCommitSha');
    S.ev.assume('Export result fields: status, branchName, pullRequestUrl, commitSha (tên field chưa chốt; harness dò theo nhiều tên)');
    t.note(`branch=${branch ?? '?'} pr=${pr ?? '?'} commit=${(commit ?? '?').toString().slice(0, 8)}`);
    if (!['SUCCEEDED', 'COMPLETED'].includes(st)) throw new Defect(`ExportOperation status=${st || '?'} (không thành công)`);
    let onGitHub = 'không kiểm tra';
    if (branch && S.cfg.sourceRepoUrl) { onGitHub = branchExists(S.cfg.sourceRepoUrl, branch) ? 'branch có trên Git' : 'branch KHÔNG có trên Git'; }
    if (onGitHub === 'branch KHÔNG có trên Git') throw new Defect(`export báo thành công nhưng ${onGitHub}`);
    t.check(Boolean(branch || pr || commit), `status=${st}; ${onGitHub}`);
  });

  await test(S, 'S3-DEMO-A7', 'Reviewer xem version/history/audit thật', '5 endpoint audit/history trả 200 và không rỗng', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    const tok = await tokenFor(S, 'mgrIndep');
    const paths = [`/api/v1/documents/${v.documentId}/versions`, `/api/v1/document-versions/${v.versionId}/changes`,
      `/api/v1/document-versions/${v.versionId}/attribution`, `/api/v1/document-versions/${v.versionId}/review-history`,
      `/api/v1/document-versions/${v.versionId}/approval-history`];
    const snap = {};
    for (const p of paths) {
      const r = await S.api.call('history ' + p.split('/').pop(), 'GET', p, { token: tok });
      if (r.status !== 200) throw new Defect(`${p}: HTTP ${r.status}`);
      if (!r.text || r.text.length < 5 || JSON.stringify(r.body) === '[]') throw new Defect(`${p}: rỗng`);
      snap[p] = r.text.length;
    }
    c.historySnapshot = snap;
    t.pass(`5/5 endpoint 200, không rỗng`);
  });

  await test(S, 'S3-DEMO-A8', 'Restart toàn bộ service, dữ liệu còn nguyên', 'sau restart: login lại được, V1 vẫn PUBLISHED cùng revision, history không đổi', async (t) => {
    const v = need(c.V1, 'A1 chưa tạo được V1');
    if (!S.cfg.restartCmd) throw new Blocked('DEMO_RESTART_CMD chưa đặt — chạy thủ công: docker compose restart, rồi chạy lại A7 và so sánh');
    const before = await getVersion(S, 'mgrIndep', v.versionId);
    execSync(S.cfg.restartCmd, { stdio: 'inherit', timeout: 300000 });
    for (let i = 0; i < 60; i++) {
      const h = await S.api.call('health after restart', 'GET', '/actuator/health', {});
      if (h.status === 200) break;
      await sleep(2000);
    }
    S.tokens = {};
    const after = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET version sau restart');
    const same = after.body?.state === 'PUBLISHED' && after.body?.revision === before.body?.revision;
    let histSame = true;
    for (const [p, len] of Object.entries(c.historySnapshot ?? {})) {
      const r = await S.api.call('history after restart', 'GET', p, { token: await tokenFor(S, 'mgrIndep') });
      if (r.status !== 200 || r.text.length !== len) histSame = false;
    }
    t.check(same && histSame, `state=${stateOf(after.body)} revision ${before.body?.revision}→${after.body?.revision}; history ${histSame ? 'giữ nguyên' : 'THAY ĐỔI'}`);
  });
}

// ---------- Kịch bản B — No Self Final Approval ----------
export async function scenarioB(S) {
  console.log('\n== Kịch bản B — No Self Final Approval');
  const c = S.ctx;
  await test(S, 'S3-DEMO-B0', 'Chuẩn bị V-B do Manager+Developer tạo, đưa tới MANAGER_APPROVAL', 'state=IN_REVIEW/MANAGER_APPROVAL', async (t) => {
    c.VB = await advanceToManagerApproval(S, await draft(S, 'mgrAuthor', 'V-B — Manager là tác giả'));
    t.check(stateOf(c.VB.view) === 'IN_REVIEW/MANAGER_APPROVAL', `state=${stateOf(c.VB.view)}`);
  });

  const denyTest = (id, title, key) => test(S, id, title, '403 (problem+json có code); state & ETag không đổi', async (t) => {
    const v = need(c.VB, 'B0 chưa chuẩn bị được V-B');
    const before = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET trước');
    const r = await finalApprove(S, key, v, before.etag);
    const after = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET sau');
    const unchanged = before.etag === after.etag && stateOf(before.body) === stateOf(after.body);
    t.note(`code=${r.problem?.code ?? '-'}`);
    if (r.status === 200) return t.fail(`BỊ CHẶN SAI: hệ thống cho ${key} Final Approve (state=${stateOf(r.body)}) — vi phạm No Self Final Approval`);
    t.check(r.status === 403 && Boolean(r.problem?.code) && unchanged,
      `HTTP ${r.status}; ${r.problem ? 'problem+json' : 'KHÔNG phải problem+json'}; ETag ${unchanged ? 'không đổi' : 'ĐÃ ĐỔI'}; state=${stateOf(after.body)}`);
  });
  await denyTest('S3-DEMO-B1', 'Manager là tác giả V-B tự Final Approve → bị chặn', 'mgrAuthor');
  await denyTest('S3-DEMO-B2', 'Tenant Owner (không có Manager role) Final Approve → bị chặn', 'owner');

  await test(S, 'S3-DEMO-B3', 'Manager độc lập Final Approve V-B (đối chứng: chặn là do independence)', '200; state=APPROVED', async (t) => {
    const v = need(c.VB, 'B0 chưa chuẩn bị được V-B');
    const r = expect(await finalApprove(S, 'mgrIndep', v), [200], 'FINAL_APPROVE');
    t.check(r.body?.state === 'APPROVED', `state=${stateOf(r.body)}`);
  });
}

// ---------- Kịch bản C — Stale SHA ----------
export async function scenarioC(S) {
  console.log('\n== Kịch bản C — Stale SHA (S02 source check, fail-closed)');
  const c = S.ctx;
  const needRepo = () => {
    need(S.cfg.sourceRepoUrl, 'DEMO_SOURCE_REPO_URL chưa đặt — không tạo/đọc được SHA thật');
    if (S.noBinding) throw new Blocked('Draft không có sourceBinding (A1 FAIL) — "stale" không có nghĩa');
  };
  const pushNew = async (msg) => {
    const before = await liveHead(S);
    let after;
    if (S.cfg.pushMode === 'manual') {
      if (!process.stdin.isTTY) throw new Blocked('DEMO_PUSH_MODE=manual cần terminal tương tác');
      const rl = (await import('node:readline/promises')).createInterface({ input: process.stdin, output: process.stdout });
      await rl.question(`  → Hãy push 1 commit mới lên ${S.cfg.branch} rồi nhấn Enter… `); rl.close();
      after = await liveHead(S);
    } else after = pushMarkerCommit(S.cfg.sourceRepoUrl, S.cfg.branch, msg);
    if (after === before) throw new Defect('head SHA không đổi sau push');
    return { before, after };
  };

  await test(S, 'S3-DEMO-C1', 'Chuẩn bị V2 bind SHA hiện tại, đưa tới MANAGER_APPROVAL', 'binding = head hiện tại (S0); state=IN_REVIEW/MANAGER_APPROVAL', async (t) => {
    needRepo();
    c.C_S0 = await liveHead(S);
    c.V2 = await advanceToManagerApproval(S, await draft(S, 'dev', 'V2 — Stale tại Approve'));
    const sha = c.V2.view?.sourceBinding?.headSha;
    t.check(sha === c.C_S0, `binding=${sha?.slice(0, 8)} live=${c.C_S0.slice(0, 8)}`);
  });

  await test(S, 'S3-DEMO-C2', 'Push commit mới lên tracked branch (head đổi)', 'head mới S1 ≠ S0', async (t) => {
    needRepo(); need(c.V2, 'C1 chưa chuẩn bị được V2');
    const { before, after } = await pushNew('S3-DEMO01: source change before approve');
    c.C_S1 = after; S.ev.meta.S1 = after;
    t.pass(`${before.slice(0, 8)} → ${after.slice(0, 8)}`);
  });

  await test(S, 'S3-DEMO-C3', 'Final Approve V2 khi source đã đổi → bị chặn (fail-closed)', '409/422 problem+json; V2 không APPROVED; ETag không đổi', async (t) => {
    need(c.C_S1, 'C2 chưa đổi được SHA'); const v = need(c.V2, 'C1 chưa chuẩn bị được V2');
    const before = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET trước');
    const r = await finalApprove(S, 'mgrIndep', v, before.etag);
    const after = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET sau');
    const unchanged = before.etag === after.etag && after.body?.state !== 'APPROVED';
    if (r.status === 200) return t.fail(`STALE KHÔNG BỊ CHẶN: V2 được Final Approve dù source đã đổi (state=${stateOf(r.body)})`);
    if (r.problem?.code && r.problem.code !== 'SOURCE_CHANGED_REVALIDATION_REQUIRED')
      t.note(`code=${r.problem.code} (contract Publish dùng SOURCE_CHANGED_REVALIDATION_REQUIRED — xác nhận mã cho Approve)`);
    t.check(blockedCodes.includes(r.status) && Boolean(r.problem?.code) && unchanged,
      `HTTP ${r.status} code=${r.problem?.code ?? '-'}; state=${stateOf(after.body)}; ETag ${unchanged ? 'không đổi' : 'ĐÃ ĐỔI'}`);
  });

  await test(S, 'S3-DEMO-C4', 'Source đổi SAU Approve, TRƯỚC Publish (receipt cũ) → Publish bị chặn, không export', 'publish 409/422; V3 vẫn APPROVED (không PUBLISHED); không có ExportOperation; (nếu có) không có branch export', async (t) => {
    needRepo(); need(c.C_S1, 'C2 chưa đổi được SHA');
    // V3 bind S1 (head hiện tại), đưa tới APPROVED hợp lệ, lấy receipt hợp lệ cho S1
    const v = await advanceToManagerApproval(S, await draft(S, 'dev', 'V3 — Stale tại Publish'));
    c.V3 = v;
    const ap = expect(await finalApprove(S, 'mgrIndep', v), [200], 'FINAL_APPROVE V3 (source còn hiện hành)');
    v.etag = ap.etag ?? (await getVersion(S, 'mgrIndep', v.versionId)).etag;
    const rc = await obtainReceipt(S, 'mgrIndep', v.versionId);
    if (!rc.validationId) throw new Blocked(`không lấy được receipt hợp lệ (${rc.error ?? 'job không trả validationId'})`);
    // Source đổi ngay sau khi có receipt
    const { after } = await pushNew('S3-DEMO01: source change after receipt, before publish');
    c.C_S2 = after; S.ev.meta.S2 = after;
    const cur = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET trước publish');
    const r = await mutate(S, 'publish with stale receipt', 'mgrIndep', `/api/v1/document-versions/${v.versionId}/publish`,
      B.publish(rc.validationId, cur.body?.revision), cur.etag);
    const post = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET sau publish');
    const ex = await S.api.call('exports after blocked publish', 'GET', `/api/v1/document-versions/${v.versionId}/exports`, { token: await tokenFor(S, 'mgrIndep') });
    const noExport = ex.status === 404 || (ex.status === 200 && items(ex.body).length === 0);
    if (r.status === 200) return t.fail(`STALE KHÔNG BỊ CHẶN: Publish thành công với source đã đổi (state=${stateOf(r.body)})`);
    t.note(`code=${r.problem?.code ?? '-'}`);
    t.check(blockedCodes.includes(r.status) && post.body?.state === 'APPROVED' && noExport,
      `HTTP ${r.status}; state=${stateOf(post.body)}; export ${noExport ? 'không tạo' : 'ĐÃ TẠO'}`);
  });

  await test(S, 'S3-DEMO-C5', 'Yêu cầu revalidation sau khi source đổi', '200/202 JobAccepted có jobId; ghi lại outcome thật', async (t) => {
    const v = need(c.V3, 'C4 chưa chuẩn bị được V3');
    const rc = await obtainReceipt(S, 'mgrIndep', v.versionId);
    if (rc.error) throw new Defect(`revalidation: ${rc.error}`);
    const jobId = findKey(rc.res.body, 'jobId');
    t.note(`outcome=${findKey(rc.job, 'outcome') ?? findKey(rc.job, 'status') ?? '?'}; validationId=${rc.validationId ? 'CÓ (kiểm tra: không được cấp cho SHA đã đổi)' : 'không'}`);
    if (rc.validationId) return t.fail('S02 vẫn cấp validationId cho source đã đổi (S2 ≠ SHA bind)');
    t.check(Boolean(jobId), `HTTP ${rc.res.status}; jobId=${jobId ?? '-'}; không cấp receipt cho source stale`);
  });
}

// ---------- Kịch bản D — Sai tenant / quyền ----------
export async function scenarioD(S) {
  console.log('\n== Kịch bản D — Sai tenant / sai quyền');
  const c = S.ctx;
  await test(S, 'S3-DEMO-D0', 'Chuẩn bị Vd (IN_REVIEW/MANAGER_APPROVAL) cho các case từ chối', 'state=IN_REVIEW/MANAGER_APPROVAL', async (t) => {
    c.VD = await advanceToManagerApproval(S, await draft(S, 'dev', 'Vd — Case từ chối'));
    t.check(stateOf(c.VD.view) === 'IN_REVIEW/MANAGER_APPROVAL', `state=${stateOf(c.VD.view)}`);
  });

  const unchangedCheck = async (v) => {
    const g = await getVersion(S, 'mgrIndep', v.versionId);
    return g.status === 200 ? { etag: g.etag, state: stateOf(g.body) } : { etag: undefined, state: `HTTP ${g.status}` };
  };

  await test(S, 'S3-DEMO-D1', 'Manager của Tenant B đọc & Final Approve Vd (Tenant A)', '401/403/404, không lộ nội dung; ETag không đổi', async (t) => {
    const v = need(c.VD, 'D0 chưa chuẩn bị được Vd');
    const before = await unchangedCheck(v);
    const rd = await getVersion(S, 'mgrB', v.versionId);
    const ap = await finalApprove(S, 'mgrB', v);
    const after = await unchangedCheck(v);
    const leaked = rd.status === 200;
    t.check(!leaked && denied.includes(ap.status) && before.etag === after.etag,
      `đọc=HTTP ${rd.status}${leaked ? ' (LỘ DỮ LIỆU)' : ''}; approve=HTTP ${ap.status}; ETag ${before.etag === after.etag ? 'không đổi' : 'ĐÃ ĐỔI'}`);
  });

  await test(S, 'S3-DEMO-D2', 'Developer (thiếu Manager role) Final Approve → bị chặn', '403; ETag không đổi', async (t) => {
    const v = need(c.VD, 'D0 chưa chuẩn bị được Vd');
    const before = await unchangedCheck(v);
    const r = await finalApprove(S, 'dev', v);
    const after = await unchangedCheck(v);
    t.check(r.status === 403 && before.etag === after.etag, `HTTP ${r.status}; ETag ${before.etag === after.etag ? 'không đổi' : 'ĐÃ ĐỔI'}`);
  });

  await test(S, 'S3-DEMO-D3', 'Publish khi chưa APPROVED (bỏ qua Staff/Manager) → bị chặn', '403/409/422; state không đổi', async (t) => {
    const v = need(c.VD, 'D0 chưa chuẩn bị được Vd');
    const before = await unchangedCheck(v);
    const r = await mutate(S, 'publish unapproved', 'mgrIndep', `/api/v1/document-versions/${v.versionId}/publish`,
      B.publish('val_not_issued', 1), before.etag);
    const after = await unchangedCheck(v);
    if (r.status === 200) return t.fail('PUBLISH THÀNH CÔNG khi chưa APPROVED — bypass governance');
    t.check([403, 409, 422].includes(r.status) && before.etag === after.etag && !after.state.startsWith('PUBLISHED'),
      `HTTP ${r.status} code=${r.problem?.code ?? '-'}; state=${after.state}`);
  });

  await test(S, 'S3-DEMO-D4', 'Không token / token sai → 401', '401 cho cả hai', async (t) => {
    const v = need(c.VD, 'D0 chưa chuẩn bị được Vd');
    const path = `/api/v1/document-versions/${v.versionId}/manager-decisions`;
    const a = await S.api.call('no token', 'POST', path, { body: B.managerDecision('FINAL_APPROVE', 'x'), idem: true, etag: v.etag });
    const b = await S.api.call('bad token', 'POST', path, { token: 'not.a.valid.jwt', body: B.managerDecision('FINAL_APPROVE', 'x'), idem: true, etag: v.etag });
    t.check(a.status === 401 && b.status === 401, `no-token=HTTP ${a.status}; bad-token=HTTP ${b.status}`);
  });

  await test(S, 'S3-DEMO-D5', 'Publish với sourceValidationReference tự khai (không do S02 cấp) → bị chặn', '409/422; không PUBLISHED (source còn hiện hành nên chỉ receipt giả mới là lý do chặn)', async (t) => {
    // Version MỚI, source còn hiện hành: nếu bị chặn thì chỉ có thể do receipt không hợp lệ, không phải do stale SHA.
    const v = await advanceToManagerApproval(S, await draft(S, 'dev', 'V5 — Receipt giả'));
    const ap = expect(await finalApprove(S, 'mgrIndep', v), [200], 'FINAL_APPROVE V5');
    v.etag = ap.etag ?? (await getVersion(S, 'mgrIndep', v.versionId)).etag;
    const cur = expect(await getVersion(S, 'mgrIndep', v.versionId), [200], 'GET');
    const r = await mutate(S, 'publish forged receipt', 'mgrIndep', `/api/v1/document-versions/${v.versionId}/publish`,
      B.publish('val_forged_by_client', cur.body?.revision), cur.etag);
    const post = await unchangedCheck(v);
    if (r.status === 200) return t.fail('PUBLISH THÀNH CÔNG với receipt giả — client tự khai được nguồn hợp lệ');
    t.check(blockedCodes.includes(r.status) && !post.state.startsWith('PUBLISHED'), `HTTP ${r.status} code=${r.problem?.code ?? '-'}; state=${post.state}`);
  });
}


// ---------- Kịch bản E — Role bị thu hồi + S01 không khả dụng (fresh authorization, T02) ----------
export async function scenarioE(S) {
  console.log('\n== Kịch bản E — Role bị thu hồi (fresh authorization) và S01 không khả dụng (fail-closed)');
  const c = S.ctx;
  const unchanged = async (v) => {
    const g = await getVersion(S, 'mgrIndep', v.versionId);
    return g.status === 200 ? { etag: g.etag, state: stateOf(g.body) } : { etag: undefined, state: `HTTP ${g.status}` };
  };

  await test(S, 'S3-DEMO-E0', 'Chuẩn bị VE tới MANAGER_APPROVAL; Manager sắp bị thu hồi đọc được VE (có token + ETag hợp lệ)', 'VE ở IN_REVIEW/MANAGER_APPROVAL; mgrRevoked đọc được (200)', async (t) => {
    need(S.fx.membershipIds?.mgrRevoked, 'fixture thiếu membershipIds.mgrRevoked — chạy lại seed');
    c.VE = await advanceToManagerApproval(S, await draft(S, 'dev', 'VE — Role bị thu hồi'));
    const r = expect(await getVersion(S, 'mgrRevoked', c.VE.versionId), [200], 'mgrRevoked đọc VE trước khi bị thu hồi');
    c.VE_etag = r.etag;
    t.check(stateOf(c.VE.view) === 'IN_REVIEW/MANAGER_APPROVAL' && Boolean(r.etag), `state=${stateOf(c.VE.view)}; mgrRevoked đọc được`);
  });

  await test(S, 'S3-DEMO-E1', 'Tenant Owner thu hồi role MANAGER của mgrRevoked (API-036)', '200; roleCodes không còn MANAGER', async (t) => {
    need(c.VE, 'E0 chưa chuẩn bị được VE');
    const dev = S.fx.roleCodes?.DEV ?? 'DEVELOPER';
    const mid = S.fx.membershipIds.mgrRevoked;
    const r = expect(await S.api.call('owner revokes MANAGER', 'PUT', `/api/v1/workspaces/${S.fx.workspaceId}/memberships/${mid}/roles`,
      { token: await tokenFor(S, 'owner'), body: B.rolesReplace([dev], S.fx.membershipRevisions?.mgrRevoked), idem: true }), [200], 'thu hồi role');
    const codes = (r.body?.roleCodes ?? r.body?.roles ?? []).map((x) => (typeof x === 'string' ? x : x.code));
    c.revoked = true;
    t.check(!codes.includes(S.fx.roleCodes?.MANAGER ?? 'MANAGER'), `roleCodes sau thu hồi=${JSON.stringify(codes)}`);
  });

  await test(S, 'S3-DEMO-E2', 'Manager đã bị thu hồi (CÙNG token cũ, ETag hợp lệ) FINAL_APPROVE → bị chặn', '403 problem+json code=PERMISSION_REVOKED; VE không đổi (ETag/state)', async (t) => {
    const v = need(c.VE, 'E0 chưa chuẩn bị được VE'); need(c.revoked, 'E1 chưa thu hồi được role');
    const before = await unchanged(v);
    const r = await finalApprove(S, 'mgrRevoked', v, c.VE_etag);          // tokenFor() dùng lại token đã cấp TRƯỚC khi thu hồi
    const after = await unchanged(v);
    const same = before.etag === after.etag && before.state === after.state;
    if (r.status === 200) return t.fail('ROLE ĐÃ THU HỒI VẪN DUYỆT ĐƯỢC — quyền đang lấy từ token cũ thay vì kiểm tra tươi qua S01');
    t.note(`code=${r.problem?.code ?? '-'}`);
    t.check(r.status === 403 && r.problem?.code === 'PERMISSION_REVOKED' && same,
      `HTTP ${r.status} code=${r.problem?.code ?? '-'}; ETag ${same ? 'không đổi' : 'ĐÃ ĐỔI'}; state=${after.state}`);
  });

  await test(S, 'S3-DEMO-E3', 'Manager đã bị thu hồi mở hàng chờ duyệt → 403', '403 (không còn thấy việc cần duyệt)', async (t) => {
    need(c.revoked, 'E1 chưa thu hồi được role');
    const r = await S.api.call('revoked manager queue', 'GET', '/api/v1/approval-queue', { token: await tokenFor(S, 'mgrRevoked') });
    t.check(r.status === 403, `HTTP ${r.status}${r.problem?.code ? ' code=' + r.problem.code : ''}`);
  });

  await test(S, 'S3-DEMO-E4', 'Đối chứng: Manager độc lập vẫn FINAL_APPROVE được VE (chặn là do thu hồi role, không phải lỗi hệ thống)', '200; state=APPROVED', async (t) => {
    const v = need(c.VE, 'E0 chưa chuẩn bị được VE');
    const r = expect(await finalApprove(S, 'mgrIndep', v), [200], 'FINAL_APPROVE bởi Manager độc lập');
    t.check(r.body?.state === 'APPROVED', `state=${stateOf(r.body)}`);
  });

  await test(S, 'S3-DEMO-E5', 'S01 không khả dụng → FINAL_APPROVE bị chặn (fail-closed), không đổi state; S01 chạy lại thì duyệt được', '503 DEPENDENCY_UNAVAILABLE; ETag/state không đổi; sau khi khởi động lại S01: 200 APPROVED', async (t) => {
    need(S.cfg.s01StopCmd && S.cfg.s01StartCmd, 'DEMO_S01_STOP_CMD / DEMO_S01_START_CMD chưa đặt — chạy thủ công: dừng S01, thử FINAL_APPROVE, kỳ vọng 503 và version không đổi');
    const v2 = await advanceToManagerApproval(S, await draft(S, 'dev', 'VE2 — S01 down'));
    const before = await unchanged(v2);
    let blocked, stillSame, ok;
    try {
      execSync(S.cfg.s01StopCmd, { stdio: 'inherit', timeout: 120000 });
      blocked = await finalApprove(S, 'mgrIndep', v2, before.etag);
    } finally {
      execSync(S.cfg.s01StartCmd, { stdio: 'inherit', timeout: 300000 });
    }
    for (let i = 0; i < 60; i++) { const h = await S.api.call('health after S01 start', 'GET', '/actuator/health', {}); if (h.status === 200) break; await sleep(2000); }
    const after = await unchanged(v2);
    stillSame = before.etag === after.etag && before.state === after.state;
    if (blocked.status === 200) return t.fail('FAIL-OPEN: S01 không khả dụng nhưng FINAL_APPROVE vẫn thành công');
    ok = await finalApprove(S, 'mgrIndep', v2, after.etag);
    t.note(`code=${blocked.problem?.code ?? '-'}`);
    t.check(blocked.status === 503 && stillSame && ok.status === 200 && ok.body?.state === 'APPROVED',
      `khi S01 tắt: HTTP ${blocked.status}; ETag ${stillSame ? 'không đổi' : 'ĐÃ ĐỔI'}; sau khi S01 chạy lại: HTTP ${ok.status} state=${stateOf(ok.body)}`);
  });
}

export const SCENARIOS = { A: scenarioA, B: scenarioB, C: scenarioC, D: scenarioD, E: scenarioE };
export { redactUrl };
