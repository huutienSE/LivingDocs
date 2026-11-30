// Seed dữ liệu demo QUA API THẬT (DoD #4: không insert DB để vượt guard).
// Thứ tự: register → provisioning (API-011/014/015) → workspace (029) → invitation (019/021)
//         → membership + roles (034/036) → collection (132) → kiểm tra Repository Connection (049).
// Ghi fixtures.local.json (có mật khẩu sinh ngẫu nhiên → file này nằm trong .gitignore, KHÔNG commit).
import { randomBytes } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { B, ROLE } from './lib/contract.mjs';
import { items } from './lib/client.mjs';

export class SeedBlocked extends Error {}

const idOf = (b, ...keys) => { for (const k of keys) if (b?.[k]) return b[k]; return undefined; };
const norm = (s) => String(s).toUpperCase().replace(/[^A-Z]/g, '');

export async function seed({ api, cfg, ev, log = console.log }) {
  const suffix = randomBytes(3).toString('hex');
  const pw = () => 'Ld!' + randomBytes(9).toString('base64url');
  const mk = (key, label) => ({ key, email: `demo.${key}.${suffix}@example.test`, password: pw(), displayName: label });
  const users = Object.fromEntries([
    mk('owner', 'Owner A (Tenant Owner)'), mk('dev', 'Dev A'), mk('staff', 'Staff A'),
    mk('mgrAuthor', 'Manager+Developer A'), mk('mgrIndep', 'Manager independent A'),
    mk('lead', 'Technical Lead A'), mk('mgrB', 'Owner/Manager B (Tenant B)'),
    mk('mgrRevoked', 'Manager A (role sẽ bị thu hồi ở kịch bản E)'),
  ].map((u) => [u.key, u]));
  const tok = {};
  const must = (r, okStatuses, what) => {
    if (!okStatuses.includes(r.status))
      throw new SeedBlocked(`${what}: HTTP ${r.status} ${r.problem?.code ?? r.networkError ?? ''} ${r.problem?.detail ?? ''}`.trim());
    return r;
  };
  const login = async (u) => {
    const r = must(await api.call(`login ${u.key}`, 'POST', '/api/v1/auth/login', { body: B.login(u.email, u.password) }), [200], `login ${u.key}`);
    if (!r.body?.accessToken) throw new SeedBlocked(`login ${u.key}: response không có accessToken`);
    tok[u.key] = r.body.accessToken;
  };

  // 0. Platform Administrator phải có sẵn (không thể tự đăng ký) — LD-DEC-028
  if (!cfg.adminEmail || !cfg.adminPassword)
    throw new SeedBlocked('Thiếu DEMO_PLATFORM_ADMIN_EMAIL / DEMO_PLATFORM_ADMIN_PASSWORD (Platform Admin bootstrap do S01 cung cấp).');
  const admin = { key: 'admin', email: cfg.adminEmail, password: cfg.adminPassword };
  await login(admin);

  // 1. Register + login
  log('· register users');
  for (const u of Object.values(users)) {
    const r = must(await api.call(`register ${u.key}`, 'POST', '/api/v1/auth/register',
      { body: B.register(u.email, u.password, u.displayName) }), [200, 201], `register ${u.key}`);
    u.identityId = idOf(r.body, 'identityId', 'id') ?? r.body?.identity?.id;
    if (!u.identityId) throw new SeedBlocked(`register ${u.key}: response không có identityId/id`);
    await login(u);
  }

  // 2. Provisioning Tenant A (owner) và Tenant B (mgrB) — LD-DEC-028: chỉ Platform Admin provision
  const provision = async (requester, orgName) => {
    const rq = must(await api.call(`provision request ${orgName}`, 'POST', '/api/v1/tenant-provisioning-requests',
      { token: tok[requester.key], body: B.provisionRequest(orgName) }), [200, 201, 202], `provision request ${orgName}`);
    const requestId = idOf(rq.body, 'requestId', 'id');
    if (!requestId) throw new SeedBlocked(`provision request ${orgName}: không có requestId/id`);
    must(await api.call(`provision decision ${orgName}`, 'POST', `/api/v1/platform/tenant-provisioning-requests/${requestId}/decisions`,
      { token: tok.admin, body: B.provisionDecision(), idem: true }), [200, 201], `provision decision ${orgName}`);
    const t = must(await api.call(`provision tenant ${orgName}`, 'POST', '/api/v1/platform/tenants',
      { token: tok.admin, body: B.provisionTenant(orgName, requester.identityId, requestId), idem: true }), [200, 201], `provision tenant ${orgName}`);
    const tenantId = idOf(t.body, 'tenantId', 'id');
    if (!tenantId) throw new SeedBlocked(`provision tenant ${orgName}: không có tenantId/id`);
    return tenantId;
  };
  tok.admin = tok.admin; // đã login ở bước 0
  log('· provision tenants');
  const tenantAId = await provision(users.owner, `Demo Org A ${suffix}`);
  const tenantBId = await provision(users.mgrB, `Demo Org B ${suffix}`);

  // 3. Workspace
  const ws = async (ownerKey, tenantId, name) => {
    const r = must(await api.call(`workspace ${name}`, 'POST', `/api/v1/tenants/${tenantId}/workspaces`,
      { token: tok[ownerKey], body: B.workspaceCreate(name) }), [200, 201], `workspace ${name}`);
    const id = idOf(r.body, 'workspaceId', 'id');
    if (!id) throw new SeedBlocked(`workspace ${name}: không có workspaceId/id`);
    return id;
  };
  log('· workspaces');
  const workspaceId = await ws('owner', tenantAId, 'demo-ws');
  const workspaceBId = await ws('mgrB', tenantBId, 'demo-ws-b');

  // 4. Role catalog → ánh xạ tên role (không hard-code mã nếu catalog khác)
  const cat = must(await api.call('role catalog', 'GET', `/api/v1/workspaces/${workspaceId}/roles`, { token: tok.owner }), [200], 'role catalog');
  const catalog = items(cat.body).map((x) => (typeof x === 'string' ? x : x.code ?? x.roleCode)).filter(Boolean);
  const code = (want) => catalog.find((c) => norm(c) === norm(want)) ?? catalog.find((c) => norm(c).includes(norm(want))) ?? want;
  if (!catalog.length) ev.assume('API-037 RoleCatalog: không đọc được danh sách → dùng mã mặc định DEVELOPER/STAFF/MANAGER/TECHNICAL_LEAD');

  // 5. Invitation → accept (single active tenant, LD-DEC-028 §6) → Workspace membership + roles
  const members = [
    ['dev', [ROLE.DEV]], ['staff', [ROLE.STAFF]], ['mgrAuthor', [ROLE.MANAGER, ROLE.DEV]],
    ['mgrIndep', [ROLE.MANAGER]], ['lead', [ROLE.LEAD]], ['mgrRevoked', [ROLE.MANAGER, ROLE.DEV]],
  ];
  log('· invitations + memberships');
  const membershipIds = {};
  const membershipRevisions = {};
  for (const [key, roles] of members) {
    const u = users[key];
    const inv = must(await api.call(`invite ${key}`, 'POST', `/api/v1/tenants/${tenantAId}/invitations`,
      { token: tok.owner, body: B.invitationCreate(u.email, tenantAId), idem: true }), [200, 201], `invite ${key}`);
    const inviteToken = inv.body?.inviteToken;
    if (!inviteToken) {
      throw new SeedBlocked(`invite ${key}: response KHÔNG trả inviteToken. Invitation là token một lần gửi qua email (LD-DEC-028); ` +
        'harness cần một trong: (a) môi trường dev trả inviteToken trong response, (b) email sink/Mailpit, (c) endpoint seed nội bộ do S01 cung cấp.');
    }
    ev.assume('API-019 InvitationCreate response chứa field inviteToken (dev/test profile)');
    must(await api.call(`accept invite ${key}`, 'POST', '/api/v1/invitations/accept',
      { token: tok[key], body: B.invitationAccept(inviteToken), idem: true }), [200, 201], `accept invite ${key}`);

    const codes = roles.map(code);
    const m = must(await api.call(`workspace membership ${key}`, 'POST', `/api/v1/workspaces/${workspaceId}/memberships`,
      { token: tok.owner, body: B.membershipCreate(u.identityId, workspaceId, codes), idem: true }), [200, 201], `membership ${key}`);
    membershipIds[key] = idOf(m.body, 'membershipId', 'id');
    membershipRevisions[key] = m.body?.revision;
    const have = (m.body?.roleCodes ?? m.body?.roles ?? []).map((x) => (typeof x === 'string' ? x : x.code));
    if (membershipIds[key] && !codes.every((c) => have.includes(c))) {
      must(await api.call(`roles ${key}`, 'PUT', `/api/v1/workspaces/${workspaceId}/memberships/${membershipIds[key]}/roles`,
        { token: tok.owner, body: B.rolesReplace(codes, m.body?.revision), etag: m.etag, idem: true }), [200], `roles ${key}`);
    }
  }
  // Tenant B: mgrB cũng là Manager của workspace B (best-effort — D1 vẫn hợp lệ nếu bước này không làm được)
  try {
    const mb = await api.call('membership mgrB', 'POST', `/api/v1/workspaces/${workspaceBId}/memberships`,
      { token: tok.mgrB, body: B.membershipCreate(users.mgrB.identityId, workspaceBId, [code(ROLE.MANAGER)]), idem: true });
    if (![200, 201].includes(mb.status)) log(`  ! mgrB không tự gán Manager trong workspace B (HTTP ${mb.status}) — chấp nhận, D1 vẫn là cross-tenant`);
  } catch (e) { log(`  ! ${e.message}`); }

  // 6. Collection (Technical Lead — FR-GOV)
  log('· collection');
  const col = must(await api.call('collection', 'POST', `/api/v1/workspaces/${workspaceId}/collections`,
    { token: tok.lead, body: B.collectionCreate('demo-docs'), idem: true }), [200, 201], 'collection');
  const collectionId = idOf(col.body, 'collectionId', 'id');
  if (!collectionId) throw new SeedBlocked('collection: không có collectionId/id');

  // 7. Repository Connection phải tạo thủ công (GitHub OAuth/App cần tương tác của người dùng)
  let repositoryConnectionId = cfg.repositoryConnectionId;
  if (!repositoryConnectionId) log('  ! DEMO_REPOSITORY_CONNECTION_ID chưa đặt → A6 (export), C (stale SHA) sẽ BLOCKED');
  else {
    const c = await api.call('repo connection', 'GET', `/api/v1/repositories/${repositoryConnectionId}/connection`, { token: tok.lead });
    if (c.status !== 200) throw new SeedBlocked(`Repository Connection ${repositoryConnectionId}: HTTP ${c.status} — kiểm tra GitHub App/OAuth và quyền của Technical Lead`);
  }

  const fx = {
    suffix, tenantAId, tenantBId, workspaceId, workspaceBId, collectionId, repositoryConnectionId, membershipIds, membershipRevisions,
    roleCodes: { DEV: code(ROLE.DEV), MANAGER: code(ROLE.MANAGER) },
    users: Object.fromEntries(Object.entries(users).map(([k, u]) => [k, { email: u.email, password: u.password, identityId: u.identityId }])),
    admin: { email: cfg.adminEmail },
  };
  writeFileSync(cfg.fixturesPath, JSON.stringify(fx, null, 2), { mode: 0o600 });
  log(`✔ seed xong → ${cfg.fixturesPath} (chứa mật khẩu — KHÔNG commit)`);
  return fx;
}
