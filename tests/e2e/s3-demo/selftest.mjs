// Chứng minh HARNESS đúng: (1) với hệ thống đúng contract → mọi test PASS;
// (2) với hệ thống bị cài lỗi → đúng test tương ứng FAIL (harness không "luôn xanh").
// Đây KHÔNG phải test của LivingDocs và KHÔNG phải evidence demo.
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { startMock } from '../mock/mock-livingdocs.mjs';
import { configFromEnv, doSeed, doRun } from '../run.mjs';

const git = (a, o = {}) => execFileSync('git', a, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], ...o });
const tmp = mkdtempSync(path.join(tmpdir(), 'ld-selftest-'));
const bare = path.join(tmp, 'source.git');
const s01Flag = path.join(tmp, 's01-down.flag');
const work = path.join(tmp, 'work');
git(['init', '--bare', '-q', '-b', 'main', bare]);
git(['clone', '-q', bare, work]);
git(['-C', work, '-c', 'user.name=t', '-c', 'user.email=t@x.test', 'commit', '--allow-empty', '-q', '-m', 'init']);
git(['-C', work, 'push', '-q', 'origin', 'HEAD:main']);

const realLog = console.log; const quiet = (on) => { console.log = on ? () => {} : realLog; };

const CASES = [
  { name: 'faithful (đúng contract)', bugs: [], expectFail: [] },
  // B3 fail theo dây chuyền: V-B đã bị approve nhầm ở B1 nên Manager độc lập không còn approve được nữa
  { name: 'bug: cho Manager tự Final Approve', bugs: ['selfApprove'], expectFail: ['S3-DEMO-B1', 'S3-DEMO-B3'] },
  { name: 'bug: không kiểm SHA khi Final Approve', bugs: ['staleApprove'], expectFail: ['S3-DEMO-C3'] },
  { name: 'bug: không kiểm SHA lúc Publish', bugs: ['stalePublish'], expectFail: ['S3-DEMO-C4'] },
  { name: 'bug: chấp nhận receipt client tự khai', bugs: ['forgedReceipt'], expectFail: ['S3-DEMO-D5'] },
  { name: 'bug: lộ dữ liệu cross-tenant', bugs: ['noIsolation'], expectFail: ['S3-DEMO-D1'] },
  // E3 fail vì hàng chờ cũng đọc quyền từ token cũ; E4 fail dây chuyền vì VE đã bị approve nhầm ở E2
  { name: 'bug: role đã thu hồi vẫn duyệt được (quyền lấy từ token cũ)', bugs: ['staleRole'], expectFail: ['S3-DEMO-E2', 'S3-DEMO-E3', 'S3-DEMO-E4'] },
  { name: 'bug: S01 không khả dụng nhưng vẫn cho duyệt (fail-open)', bugs: ['failOpenOnS01Down'], expectFail: ['S3-DEMO-E5'] },
  { name: 'thiếu DEMO_S01_STOP/START_CMD → E5 phải BLOCKED (không PASS/FAIL giả)', bugs: [], expectFail: [], expectBlocked: ['S3-DEMO-E5'], noS01Cmd: true },
];

let bad = 0;
for (const c of CASES) {
  const mock = await startMock({ repoUrl: bare, branch: 'main', adminEmail: 'admin@x.test', adminPassword: 'Admin!pw1', bugs: c.bugs, s01Flag });
  const cfg = { ...configFromEnv({}), baseUrl: mock.url, sourceRepoUrl: bare, branch: 'main', repositoryConnectionId: 'repo-1',
    restartCmd: 'true', adminEmail: 'admin@x.test', adminPassword: 'Admin!pw1',
    ...(c.noS01Cmd ? {} : {
      s01StopCmd: `node -e "require('node:fs').writeFileSync('${s01Flag}', '')"`,
      s01StartCmd: `node -e "require('node:fs').rmSync('${s01Flag}', {force:true})"`,
    }),
    fixturesPath: path.join(tmp, 'fx.json'), evidenceDir: path.join(tmp, 'evidence') };
  quiet(true);
  const s = await doSeed(cfg);
  const r = s.code === 0 ? await doRun(cfg, 'all', s.fx) : s;
  quiet(false);
  await mock.close();
  const res = JSON.parse(readFileSync(path.join(r.dir, 'results.json'), 'utf8')).results;
  const failed = res.filter((x) => x.status === 'FAIL').map((x) => x.id).sort();
  const blocked = res.filter((x) => x.status === 'BLOCKED').map((x) => x.id);
  const ok = JSON.stringify(failed) === JSON.stringify([...c.expectFail].sort()) && JSON.stringify([...blocked].sort()) === JSON.stringify([...(c.expectBlocked ?? [])].sort()) && res.length > 20;
  if (!ok) bad++;
  console.log(`${ok ? '✔' : '✘'} ${c.name}\n    tests=${res.length} FAIL=[${failed}] BLOCKED=[${blocked}] (kỳ vọng FAIL=[${c.expectFail}] BLOCKED=[${c.expectBlocked ?? []}])`);
  if (!ok) for (const x of res.filter((y) => y.status !== 'PASS')) console.log(`      ${x.status} ${x.id}: ${x.actual}`);
}
rmSync(tmp, { recursive: true, force: true });
console.log(bad ? `\nSELFTEST FAIL (${bad}/${CASES.length})` : `\nSELFTEST OK (${CASES.length}/${CASES.length}) — harness phát hiện đúng từng lỗi cài sẵn`);
process.exit(bad ? 1 : 0);
