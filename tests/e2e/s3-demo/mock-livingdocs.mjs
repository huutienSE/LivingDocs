// !!! MOCK — CHỈ ĐỂ TỰ KIỂM CHỨNG HARNESS, TUYỆT ĐỐI KHÔNG LÀM BẰNG CHỨNG DEMO !!!
// Cài đặt tối thiểu hành vi theo LD-API-001 v0.4.1 + SRS để harness có "hệ thống" mà chạy thử.
// `bugs` cho phép cài lỗi có chủ đích (self-approve, stale SHA, forged receipt, lộ tenant)
// để chứng minh harness phát hiện được lỗi (không phải lúc nào cũng PASS).
import http from 'node:http';
import { randomUUID, randomBytes } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { headSha } from '../lib/source.mjs';

const ROLES = ['DEVELOPER', 'STAFF', 'MANAGER', 'TECHNICAL_LEAD'];
const git = (a) => execFileSync('git', a, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });

// s01Flag: đường dẫn file; file TỒN TẠI = S01 "đang tắt". Dùng file thay vì HTTP để lệnh dừng/khởi động S01 không bị khoá chết
// khi mock chạy chung tiến trình với bộ test (execSync chặn event loop).
export function startMock({ repoUrl, branch = 'main', adminEmail, adminPassword, bugs = [], s01Flag }) {
  const bug = (b) => bugs.includes(b);
  const db = { users: new Map(), byEmail: new Map(), tokens: new Map(), reqs: new Map(), tenants: new Map(),
    ws: new Map(), invites: new Map(), members: [], cols: new Map(), docs: new Map(), vers: new Map(),
    receipts: new Map(), jobs: new Map(), exports: [], idem: new Map(), claims: new Map(), s01Down: false };
  const addUser = (email, password, displayName, platformAdmin = false) => {
    const u = { id: randomUUID(), email, password, displayName, platformAdmin, tenantId: null, ownerOf: new Set() };
    db.users.set(u.id, u); db.byEmail.set(email, u); return u;
  };
  addUser(adminEmail, adminPassword, 'Platform Admin', true);

  const send = (res, status, body, headers = {}) => {
    res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
    res.end(body === undefined ? '' : JSON.stringify(body));
  };
  const problem = (res, status, code, detail) => {
    res.writeHead(status, { 'Content-Type': 'application/problem+json' });
    res.end(JSON.stringify({ type: `urn:livingdocs:error:${code}`, title: code, status, code, detail,
      instance: `urn:ld:occurrence:${randomUUID()}` }));
  };
  const formerRolesOf = (u, wsId) => new Set(db.members.filter((m) => m.workspaceId === wsId && m.identityId === u.id).flatMap((m) => [...m.former]));
  const rolesOf = (u, wsId) => new Set(db.members.filter((m) => m.workspaceId === wsId && m.identityId === u.id).flatMap((m) => [...m.roles]));
  const view = (v) => ({ documentId: v.documentId, versionId: v.id, state: v.state, reviewStage: v.stage,
    revision: v.revision, sourceBinding: v.sourceBinding, createdBy: v.creatorId });
  const etag = (v) => `"rev-${v.revision}"`;
  const bump = (v, who, what) => { v.revision++; v.changes.push({ at: new Date().toISOString(), actorId: who.id, what, role: 'HUMAN' }); };
  const liveHead = () => headSha(repoUrl, branch);

  const handler = async (req, res) => {
    const url = new URL(req.url, 'http://x'); const p = url.pathname; const m = req.method;
    let raw = ''; for await (const c of req) raw += c;
    let body; try { body = raw ? JSON.parse(raw) : {}; } catch { return problem(res, 400, 'MALFORMED_JSON', 'body'); }
    const auth = req.headers.authorization?.replace(/^Bearer /, '');
    const me = auth && db.tokens.has(auth) ? db.users.get(db.tokens.get(auth)) : null;
    const need = () => { if (!me) { problem(res, 401, 'UNAUTHENTICATED', 'token thiếu/sai'); return false; } return true; };
    let r;

    if (p === '/actuator/health') return send(res, 200, { status: 'UP' });
    if (m === 'POST' && p === '/__mock/s01') { db.s01Down = body.down === true; return send(res, 200, { s01Down: db.s01Down }); } // MOCK ONLY: simulates S01 stop/start
    if (m === 'POST' && p === '/api/v1/auth/register') {
      if (db.byEmail.has(body.email)) return problem(res, 409, 'EMAIL_TAKEN', 'trùng email');
      const u = addUser(body.email, body.password, body.displayName); return send(res, 201, { identityId: u.id, email: u.email });
    }
    if (m === 'POST' && p === '/api/v1/auth/login') {
      const u = db.byEmail.get(body.email);
      if (!u || u.password !== body.password) return problem(res, 401, 'INVALID_CREDENTIALS', 'sai thông tin');
      const t = 'ldmock.' + randomBytes(12).toString('hex'); db.tokens.set(t, u.id);
      const snap = new Map(); for (const mm of db.members.filter((x) => x.identityId === u.id)) snap.set(mm.workspaceId, new Set(mm.roles)); db.claims.set(t, snap);
      return send(res, 200, { accessToken: t, tokenType: 'Bearer', expiresIn: 900 });
    }
    if (!need()) return;

    // ---- provisioning / tenant / workspace
    if (m === 'POST' && p === '/api/v1/tenant-provisioning-requests') {
      const id = randomUUID(); db.reqs.set(id, { id, requester: me.id, org: body.organizationName, approved: false }); return send(res, 201, { requestId: id });
    }
    if ((r = p.match(/^\/api\/v1\/platform\/tenant-provisioning-requests\/([^/]+)\/decisions$/)) && m === 'POST') {
      if (!me.platformAdmin) return problem(res, 403, 'FORBIDDEN', 'cần Platform Admin');
      const q = db.reqs.get(r[1]); if (!q) return problem(res, 404, 'NOT_FOUND', 'request'); q.approved = body.decision === 'APPROVE'; return send(res, 200, { requestId: q.id, decision: body.decision });
    }
    if (m === 'POST' && p === '/api/v1/platform/tenants') {
      if (!me.platformAdmin) return problem(res, 403, 'FORBIDDEN', 'cần Platform Admin');
      const q = db.reqs.get(body.approvedProvisionRequestId); if (!q?.approved) return problem(res, 422, 'PROVISION_NOT_APPROVED', 'chưa duyệt');
      const t = { id: randomUUID(), name: body.organizationName }; db.tenants.set(t.id, t);
      const owner = db.users.get(body.requesterIdentityId); owner.tenantId = t.id; owner.ownerOf.add(t.id); return send(res, 201, { tenantId: t.id });
    }
    if ((r = p.match(/^\/api\/v1\/tenants\/([^/]+)\/workspaces$/)) && m === 'POST') {
      if (!me.ownerOf.has(r[1])) return problem(res, 403, 'FORBIDDEN', 'cần Tenant Owner');
      const w = { id: randomUUID(), tenantId: r[1], name: body.name }; db.ws.set(w.id, w); return send(res, 201, { workspaceId: w.id });
    }
    if ((r = p.match(/^\/api\/v1\/workspaces\/([^/]+)\/roles$/)) && m === 'GET') return send(res, 200, { items: ROLES.map((code) => ({ code })) });
    if ((r = p.match(/^\/api\/v1\/tenants\/([^/]+)\/invitations$/)) && m === 'POST') {
      if (!me.ownerOf.has(r[1])) return problem(res, 403, 'FORBIDDEN', 'cần Tenant Owner');
      const tok = randomBytes(10).toString('hex'); db.invites.set(tok, { tenantId: r[1], email: body.invitedEmail });
      return send(res, 201, { invitationId: randomUUID(), inviteToken: tok });
    }
    if (m === 'POST' && p === '/api/v1/invitations/accept') {
      const inv = db.invites.get(body.inviteToken); if (!inv || inv.email !== me.email) return problem(res, 404, 'INVITATION_NOT_FOUND', 'token');
      if (me.tenantId && me.tenantId !== inv.tenantId) return problem(res, 409, 'ACTIVE_TENANT_MEMBERSHIP_EXISTS', 'single-tenant');
      me.tenantId = inv.tenantId; db.invites.delete(body.inviteToken); return send(res, 200, { tenantId: inv.tenantId });
    }
    if ((r = p.match(/^\/api\/v1\/workspaces\/([^/]+)\/memberships$/)) && m === 'POST') {
      const w = db.ws.get(r[1]); if (!w || !me.ownerOf.has(w.tenantId)) return problem(res, 403, 'FORBIDDEN', 'cần Tenant Owner');
      const t = db.users.get(body.identityId); if (!t || t.tenantId !== w.tenantId) return problem(res, 422, 'NOT_TENANT_MEMBER', 'chưa là member tenant');
      const mem = { id: randomUUID(), workspaceId: w.id, identityId: t.id, roles: new Set(body.roleCodes ?? []), former: new Set(), revision: 1 }; db.members.push(mem);
      return send(res, 201, { membershipId: mem.id, roleCodes: [...mem.roles], revision: mem.revision }, { ETag: '"m-1"' });
    }
    if ((r = p.match(/^\/api\/v1\/workspaces\/([^/]+)\/memberships\/([^/]+)\/roles$/)) && m === 'PUT') {
      const w = db.ws.get(r[1]); if (!w || !me.ownerOf.has(w.tenantId)) return problem(res, 403, 'FORBIDDEN_SCOPE', 'cần Tenant Owner');
      const mem = db.members.find((x) => x.id === r[2] && x.workspaceId === w.id); if (!mem) return problem(res, 404, 'NOT_FOUND', 'membership');
      if (body.expectedRevision !== undefined && body.expectedRevision !== mem.revision) return problem(res, 412, 'REVISION_CONFLICT', 'revision lệch');
      const next = new Set(body.roleCodes ?? []); for (const role of mem.roles) if (!next.has(role)) mem.former.add(role);
      mem.roles = next; mem.revision++;
      return send(res, 200, { membershipId: mem.id, roleCodes: [...mem.roles], revision: mem.revision }, { ETag: `"m-${mem.revision}"` });
    }
    if ((r = p.match(/^\/api\/v1\/workspaces\/([^/]+)\/collections$/)) && m === 'POST') {
      if (!rolesOf(me, r[1]).has('TECHNICAL_LEAD')) return problem(res, 403, 'FORBIDDEN', 'cần Technical Lead');
      const c = { id: randomUUID(), workspaceId: r[1] }; db.cols.set(c.id, c); return send(res, 201, { collectionId: c.id });
    }
    if ((r = p.match(/^\/api\/v1\/repositories\/([^/]+)\/connection$/)) && m === 'GET') return send(res, 200, { repositoryConnectionId: r[1], status: 'ACTIVE' });

    // ---- documents / versions
    if ((r = p.match(/^\/api\/v1\/workspaces\/([^/]+)\/documents$/)) && m === 'POST') {
      const w = db.ws.get(r[1]); if (!w || w.tenantId !== me.tenantId) return problem(res, 404, 'NOT_FOUND', 'workspace');
      if (!rolesOf(me, w.id).has('DEVELOPER')) return problem(res, 403, 'FORBIDDEN', 'cần Developer');
      const d = { id: randomUUID() }; const v = { id: randomUUID(), documentId: d.id, workspaceId: w.id, tenantId: w.tenantId, state: 'DRAFT', stage: null,
        revision: 1, creatorId: me.id, editors: new Set([me.id]), staffPass: false, reviews: [], approvals: [], changes: [], idemDone: new Set(),
        sourceBinding: { targetKind: 'TRACKED_BRANCH', targetRef: `refs/heads/${branch}`, headSha: liveHead(), configRevision: 'cfg-1' } };
      v.changes.push({ at: new Date().toISOString(), actorId: me.id, what: 'CREATED_DRAFT', role: 'HUMAN' });
      d.versions = [v.id]; db.docs.set(d.id, d); db.vers.set(v.id, v);
      return send(res, 201, { documentId: d.id, versionId: v.id, state: v.state });
    }
    if ((r = p.match(/^\/api\/v1\/document-versions\/([^/]+)(?:\/([a-z-]+))?$/))) {
      const v = db.vers.get(r[1]); const sub = r[2];
      const scoped = v && (bug('noIsolation') || me.tenantId === v.tenantId);
      if (!scoped) return problem(res, 404, 'NOT_FOUND', 'version');
      const role = rolesOf(me, v.workspaceId);
      const gate = (needRole) => {
        const eff = bug('staleRole') ? (db.claims.get(auth)?.get(v.workspaceId) ?? new Set()) : role;
        if (needRole === 'MANAGER' && (db.s01Down || (s01Flag && existsSync(s01Flag)))) {
          if (!bug('failOpenOnS01Down')) { problem(res, 503, 'DEPENDENCY_UNAVAILABLE', 'S01 không khả dụng — không chứng minh được quyền (fail-closed)'); return false; }
        } else if (needRole && !eff.has(needRole)) {
          problem(res, 403, formerRolesOf(me, v.workspaceId).has(needRole) ? 'PERMISSION_REVOKED' : 'FORBIDDEN_SCOPE', `cần role ${needRole}`); return false;
        }
        if (m === 'POST' && sub !== 'exports' && sub !== 'revalidations') {
          if (!req.headers['if-match']) { problem(res, 428, 'PRECONDITION_REQUIRED', 'thiếu If-Match'); return false; }
          if (!req.headers['idempotency-key']) { problem(res, 428, 'IDEMPOTENCY_KEY_REQUIRED', 'thiếu Idempotency-Key'); return false; }
          if (req.headers['if-match'] !== etag(v)) { problem(res, 412, 'REVISION_CONFLICT', 'ETag không khớp'); return false; }
        }
        return true;
      };
      const out = (status = 200) => send(res, status, view(v), { ETag: etag(v) });
      if (!sub && m === 'GET') return out();
      if (sub === 'evidence' && m === 'GET') return send(res, 200, { items: [{ id: `ev_${v.id.slice(0, 8)}`, evidenceRef: `ev_${v.id.slice(0, 8)}` }] });
      if (sub === 'review-history') return send(res, 200, { items: v.reviews });
      if (sub === 'approval-history') return send(res, 200, { items: v.approvals });
      if (sub === 'changes') return send(res, 200, { items: v.changes });
      if (sub === 'attribution') return send(res, 200, { items: [{ actorId: v.creatorId, role: 'HUMAN', action: 'CREATED' }, ...v.reviews.map((x) => ({ actorId: x.actorId, role: 'STAFF' }))] });
      if (sub === 'exports' && m === 'GET') return send(res, 200, { items: db.exports.filter((e) => e.versionId === v.id) });

      if (sub === 'submit' && m === 'POST') {
        if (!gate('DEVELOPER')) return;
        if (v.state !== 'DRAFT') return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', v.state);
        v.state = 'IN_REVIEW'; v.stage = 'STAFF_REVIEW'; bump(v, me, 'SUBMITTED'); return out();
      }
      if (sub === 'staff-decisions' && m === 'POST') {
        if (!gate('STAFF')) return;
        if (v.state !== 'IN_REVIEW' || v.stage !== 'STAFF_REVIEW') return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', 'không ở STAFF_REVIEW');
        v.reviews.push({ at: new Date().toISOString(), actorId: me.id, decision: body.decision });
        if (body.decision === 'PASS') { v.stage = 'MANAGER_APPROVAL'; v.staffPass = true; } else { v.state = 'DRAFT'; v.stage = null; }
        bump(v, me, `STAFF_${body.decision}`); return out();
      }
      if (sub === 'manager-decisions' && m === 'POST') {
        if (!gate('MANAGER')) return;
        if (v.state !== 'IN_REVIEW' || v.stage !== 'MANAGER_APPROVAL') return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', 'không ở MANAGER_APPROVAL');
        if (!bug('selfApprove') && (v.creatorId === me.id || v.editors.has(me.id))) return problem(res, 403, 'NO_SELF_FINAL_APPROVAL', 'author/editor không được tự final-approve');
        if (!v.staffPass) return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', 'thiếu Staff PASS');
        if (!bug('staleApprove') && liveHead() !== v.sourceBinding.headSha) return problem(res, 409, 'SOURCE_CHANGED_REVALIDATION_REQUIRED', 'source đã đổi');
        if (body.decision !== 'FINAL_APPROVE') return problem(res, 422, 'UNSUPPORTED_DECISION', body.decision);
        v.state = 'APPROVED'; v.stage = null; v.approvals.push({ at: new Date().toISOString(), actorId: me.id, decision: 'FINAL_APPROVE', headSha: v.sourceBinding.headSha });
        bump(v, me, 'FINAL_APPROVED'); return out();
      }
      if (sub === 'revalidations' && m === 'POST') {
        const id = randomUUID(); const cur = liveHead(); const ok = cur === v.sourceBinding.headSha; const job = { jobId: id, status: 'COMPLETED', result: { outcome: ok ? 'SOURCE_CURRENT' : 'SOURCE_CHANGED' } };
        if (ok) { const val = `val_${randomBytes(6).toString('hex')}`; db.receipts.set(val, { versionId: v.id, headSha: cur, expiresAt: Date.now() + 120000 }); job.result.validationId = val; }
        db.jobs.set(id, job);
        return send(res, 202, { jobId: id, status: 'ACCEPTED', statusUrl: `/api/v1/jobs/${id}`, correlationId: req.headers['x-correlation-id'], acceptedAt: new Date().toISOString() });
      }
      if (sub === 'publish' && m === 'POST') {
        if (!gate('MANAGER')) return;
        if (v.state !== 'APPROVED') return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', `state=${v.state}`);
        const rc = db.receipts.get(body.sourceValidationReference);
        if (!bug('forgedReceipt') && (!rc || rc.versionId !== v.id || rc.expiresAt < Date.now())) return problem(res, 422, 'SOURCE_EVIDENCE_INSUFFICIENT', 'receipt không hợp lệ/hết hạn');
        if (!bug('stalePublish') && (liveHead() !== (rc?.headSha ?? v.sourceBinding.headSha) || liveHead() !== v.sourceBinding.headSha)) return problem(res, 409, 'SOURCE_CHANGED_REVALIDATION_REQUIRED', 'source đã đổi sau receipt');
        v.state = 'PUBLISHED'; v.stage = null; bump(v, me, 'PUBLISHED'); return out();
      }
      if (sub === 'exports' && m === 'POST') {
        if (!gate('MANAGER')) return;
        if (v.state !== 'PUBLISHED') return problem(res, 409, 'STATE_TRANSITION_FORBIDDEN', 'chỉ export PUBLISHED');
        const branchName = `ld-export/${v.id.slice(0, 8)}`; const dir = mkdtempSync(path.join(tmpdir(), 'ld-mock-exp-'));
        try {
          git(['clone', '--quiet', '--depth', '1', '--branch', branch, repoUrl, dir]);
          git(['-C', dir, 'checkout', '-q', '-b', branchName]); writeFileSync(path.join(dir, `docs-${v.id.slice(0, 8)}.md`), '# exported\n');
          git(['-C', dir, 'add', '-A']); git(['-C', dir, '-c', 'user.name=ld-mock', '-c', 'user.email=m@x.test', 'commit', '-q', '-m', 'export']);
          git(['-C', dir, 'push', '-q', 'origin', branchName]);
          const op = { operationId: body.operationId, versionId: v.id, status: 'SUCCEEDED', branchName, commitSha: git(['-C', dir, 'rev-parse', 'HEAD']).trim(), pullRequestUrl: `mock://pr/${db.exports.length + 1}` };
          db.exports.push(op); return send(res, 202, op);
        } finally { rmSync(dir, { recursive: true, force: true }); }
      }
    }
    if ((r = p.match(/^\/api\/v1\/jobs\/([^/]+)$/)) && m === 'GET') { const j = db.jobs.get(r[1]); return j ? send(res, 200, j) : problem(res, 404, 'NOT_FOUND', 'job'); }
    if (m === 'GET' && (p === '/api/v1/review-queue' || p === '/api/v1/approval-queue')) {
      const stage = p.includes('review') ? 'STAFF_REVIEW' : 'MANAGER_APPROVAL'; const need = p.includes('review') ? 'STAFF' : 'MANAGER';
      const mine = db.members.filter((x) => x.identityId === me.id);
      const effHas = (x) => (bug('staleRole') ? (db.claims.get(auth)?.get(x.workspaceId) ?? new Set()) : x.roles).has(need);
      if (!mine.some(effHas)) return problem(res, 403, mine.some((x) => x.former.has(need)) ? 'PERMISSION_REVOKED' : 'FORBIDDEN_SCOPE', `cần role ${need}`);
      return send(res, 200, { items: [...db.vers.values()].filter((v) => v.tenantId === me.tenantId && v.stage === stage && rolesOf(me, v.workspaceId).has(need)).map(view) });
    }
    if ((r = p.match(/^\/api\/v1\/documents\/([^/]+)\/versions$/)) && m === 'GET') {
      const d = db.docs.get(r[1]); const vs = (d?.versions ?? []).map((id) => db.vers.get(id)).filter((v) => v.tenantId === me.tenantId);
      return d && vs.length ? send(res, 200, { items: vs.map(view) }) : problem(res, 404, 'NOT_FOUND', 'document');
    }
    return problem(res, 404, 'NOT_FOUND', `${m} ${p} (mock không cài)`);
  };

  const server = http.createServer((req, res) => handler(req, res).catch((e) => { res.writeHead(500); res.end(String(e.stack)); }));
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () =>
    resolve({ url: `http://127.0.0.1:${server.address().port}`, close: () => new Promise((r) => server.close(r)) })));
}
