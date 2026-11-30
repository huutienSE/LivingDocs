#!/usr/bin/env node
// Cách dùng:
//   node run.mjs seed                 # tạo dữ liệu demo qua API thật → fixtures.local.json
//   node run.mjs run [A|B|C|D|all]    # chạy kịch bản, ghi evidence/<runId>/{report.md,calls.jsonl,results.json}
//   node run.mjs all                  # seed + run all
// Exit code: 0 = tất cả PASS · 1 = có FAIL · 2 = không FAIL nhưng có BLOCKED (chưa chứng minh được)
import { readFileSync, existsSync } from 'node:fs';
import { execSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';
import { Evidence } from './lib/evidence.mjs';
import { Api } from './lib/client.mjs';
import { bind } from './lib/contract.mjs';
import { seed, SeedBlocked } from './seed.mjs';
import { SCENARIOS, redactUrl } from './scenarios.mjs';

export function configFromEnv(env = process.env) {
  return {
    baseUrl: env.LD_GATEWAY_URL ?? 'http://127.0.0.1:8081',
    sourceRepoUrl: env.DEMO_SOURCE_REPO_URL,
    branch: env.DEMO_TRACKED_BRANCH ?? 'main',
    repositoryConnectionId: env.DEMO_REPOSITORY_CONNECTION_ID,
    pushMode: env.DEMO_PUSH_MODE ?? 'git',
    restartCmd: env.DEMO_RESTART_CMD,
    s01StopCmd: env.DEMO_S01_STOP_CMD,
    s01StartCmd: env.DEMO_S01_START_CMD,
    adminEmail: env.DEMO_PLATFORM_ADMIN_EMAIL,
    adminPassword: env.DEMO_PLATFORM_ADMIN_PASSWORD,
    fixturesPath: env.DEMO_FIXTURES ?? './fixtures.local.json',
    evidenceDir: env.DEMO_EVIDENCE_DIR ?? './evidence',
  };
}

function newEvidence(cfg, extra = {}) {
  let sha = 'n/a';
  try { sha = execSync('git rev-parse HEAD', { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim(); } catch { /* không phải git repo */ }
  const ev = new Evidence({ dir: cfg.evidenceDir, meta: { gateway: cfg.baseUrl, harnessCommit: sha,
    sourceRepo: redactUrl(cfg.sourceRepoUrl) || '(chưa đặt)', trackedBranch: cfg.branch,
    repositoryConnectionId: cfg.repositoryConnectionId || '(chưa đặt)', ...extra } });
  bind(ev);
  return ev;
}
const exitCode = (s) => (s.FAIL ? 1 : s.BLOCKED ? 2 : 0);

export async function doSeed(cfg) {
  const ev = newEvidence(cfg, { phase: 'seed' });
  const api = new Api({ baseUrl: cfg.baseUrl, ev });
  const t = ev.test('S3-DEMO-SEED', 'Seed dữ liệu demo qua API thật', 'Tenant A/B, workspace, 7 user với role đúng, collection tạo xong');
  try {
    const fx = await seed({ api, cfg, ev });
    t.pass('seed hoàn tất');
    const out = ev.finish();
    return { fx, ...out, code: 0 };
  } catch (e) {
    if (e instanceof SeedBlocked) t.blocked(e.message); else t.fail(`exception: ${e.stack ?? e.message}`);
    const out = ev.finish();
    return { ...out, code: e instanceof SeedBlocked ? 2 : 1 };
  }
}

export async function doRun(cfg, which = 'all', fxOverride) {
  let fx = fxOverride;
  if (!fx) {
    if (!existsSync(cfg.fixturesPath)) { console.error(`Chưa có ${cfg.fixturesPath} — chạy "node run.mjs seed" trước.`); return { code: 2 }; }
    fx = JSON.parse(readFileSync(cfg.fixturesPath, 'utf8'));
  }
  if (cfg.repositoryConnectionId) fx.repositoryConnectionId = cfg.repositoryConnectionId;
  const ev = newEvidence(cfg, { phase: `run ${which}` });
  const api = new Api({ baseUrl: cfg.baseUrl, ev });
  const S = { api, ev, fx, cfg, tokens: {}, ctx: {} };
  const keys = which === 'all' ? ['A', 'B', 'C', 'D', 'E'] : which.toUpperCase().split(',');
  for (const k of keys) {
    if (!SCENARIOS[k]) { console.error(`Kịch bản không tồn tại: ${k}`); return { code: 2 }; }
    await SCENARIOS[k](S);
  }
  const out = ev.finish();
  console.log(`\nKết quả: PASS=${out.summary.PASS} FAIL=${out.summary.FAIL} BLOCKED=${out.summary.BLOCKED}`);
  console.log(`Evidence: ${out.dir}/report.md`);
  return { ...out, code: exitCode(out.summary) };
}

async function cli() {
  const [cmd = 'help', arg] = process.argv.slice(2);
  const cfg = configFromEnv();
  let res;
  if (cmd === 'seed') res = await doSeed(cfg);
  else if (cmd === 'run') res = await doRun(cfg, arg ?? 'all');
  else if (cmd === 'all') { const s = await doSeed(cfg); res = s.code ? s : await doRun(cfg, 'all', s.fx); }
  else { console.log('Dùng: node run.mjs seed | run [A|B|C|D|all] | all   (xem README.md)'); return; }
  if (cmd === 'seed') console.log(`Evidence: ${res.dir}/report.md`);
  process.exitCode = res.code;
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) cli();
