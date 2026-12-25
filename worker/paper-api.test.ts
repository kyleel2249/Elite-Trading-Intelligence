import test from "node:test";
import assert from "node:assert/strict";
import { handlePaper, type PaperEnv } from "./algo/paper-api.ts";
import { KVPaperStore, PaperEngine } from "./algo/paper.ts";
import worker from "./index.ts";
import { series } from "./algo/fixtures.ts";
import { bybitCompat } from "./test-support/bybit-compat.ts";

const TOKEN = "t".repeat(40), NOW = Date.UTC(2026, 10, 9, 12, 0, 0), PX = series(300, { drift: 0.25, noise: 0.8, seed: 7, stepMs: 900000, end: 0 }).at(-1)![4]; // every timeframe ends at this same price in the fixture
const MS: Record<string, number> = { "1m": 60000, "5m": 300000, "15m": 900000, "30m": 1800000, "1h": 3600000, "4h": 14400000, "1d": 86400000, "1w": 604800000 };
function fakeKV() {
  const m = new Map<string, string>();
  return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, list: async (o: { prefix: string; limit?: number }) => ({ keys: [...m.keys()].filter(k => k.startsWith(o.prefix)).sort().slice(0, o.limit ?? 1000).map(name => ({ name })) }) };
}
interface World { clock: number; minuteOverride: ((interval: string) => unknown[][] | null) | null;externalCalls: string[]; depthOk: boolean }
const world: World = { clock: NOW, minuteOverride: null, externalCalls: [], depthOk: true };
const fetchImpl = bybitCompat((async (input: any, init?: any) => {
  const u = new URL(String(input));
  if (u.host !== "data-api.binance.vision") { world.externalCalls.push(u.host); return new Response("down", { status: 500 }); }
  if (u.pathname.includes("klines")) {
    const iv = u.searchParams.get("interval") || "1h", ov = world.minuteOverride?.(iv);
    if (ov) return new Response(JSON.stringify(ov), { status: 200 });
    const step = MS[iv], rows = series(300, { drift: 0.25, noise: 0.8, seed: 7, stepMs: step, end: world.clock - step * 0.5 });
    return new Response(JSON.stringify(rows.map(k => [k[0], String(k[1]), String(k[2]), String(k[3]), String(k[4]), String(k[5]), 0, "0", 1, "0", "0", "0"])), { status: 200 });
  }
  if (u.pathname.includes("depth") && world.depthOk) return new Response(JSON.stringify({ lastUpdateId: 1, bids: Array.from({ length: 50 }, (_, i) => [String(PX - 0.01 - i * 0.01), "50"]), asks: Array.from({ length: 50 }, (_, i) => [String(PX + 0.01 + i * 0.01), "50"]) }), { status: 200 });
  return new Response("down", { status: 500 });
}) as typeof fetch);
const realFetch = globalThis.fetch;
test.beforeEach(() => { globalThis.fetch = fetchImpl; world.clock = NOW; world.minuteOverride = null; world.externalCalls = []; world.depthOk = true; });
test.afterEach(() => { globalThis.fetch = realFetch; });

const mkEnv = (o: Partial<PaperEnv> = {}): PaperEnv & { kv: ReturnType<typeof fakeKV> } => { const kv = fakeKV(); return { ETI_EXECUTION_TOKEN: TOKEN, ETI_EXECUTION_LOG: kv as any,  ETI_ROUND_TRIP_COST_BPS: "0", MARKET_PROVIDER_ORDER: "binance,bybit,okx", ...o, kv } as any; };
const call = (env: PaperEnv, path: string, method = "GET", body?: unknown, token: string | null = TOKEN) =>
  handlePaper(new Request("https://eti.test" + path, { method, headers: { ...(token ? { authorization: "Bearer " + token } : {}), "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) }), env, { now: () => world.clock, fetchImpl });
const json = async (r: Response) => r.json() as Promise<any>;
const openOnce = async (env: PaperEnv) => {
  const store = new KVPaperStore(env.ETI_EXECUTION_LOG as any);
  const engine = await PaperEngine.create(store, { startingEquity: 10000, riskFraction: 0.005, maxNotionalFraction: 0.5, maxOrderQuantity: 100, feeRate: 0, slippageBps: 0 }, world.clock);
  const plan: any = {
    symbol: "XAUUSDT", decision: "BUY", generatedAt: new Date(world.clock).toISOString(),
    expiresAt: new Date(world.clock + 60_000).toISOString(), entryZone: [PX - 1, PX + 1], stopLoss: PX - 1,
    takeProfits: [{ label: "TP1", price: PX + 1 }, { label: "TP2", price: PX + 2 }, { label: "TP3", price: PX + 3 }],
    confidence: 0.8, reasons: ["test seed"], fusion: { direction: "long", acceptedEngine: "both", swift: { regime: "bullish" }, gainz: { regime: "bullish" } },
  };
  const event = await engine.open(plan, PX, world.clock);
  return { executed: event.type === "OPENED", event };
};

test("every route requires the bearer token; unknown paths and withdrawal-style paths do not exist", async () => {
  const env = mkEnv();
  for (const [p, m] of [["/api/paper/status", "GET"], ["/api/paper/performance", "GET"], ["/api/paper/audit", "GET"], ["/api/paper/evaluate", "POST"], ["/api/paper/tick", "POST"], ["/api/paper/kill", "POST"]] as const) {
    assert.equal((await call(env, p, m, m === "POST" ? {} : undefined, null)).status, 401, p + " without token");
    assert.equal((await call(env, p, m, m === "POST" ? {} : undefined, "x".repeat(40))).status, 401, p + " wrong token");
  }
  assert.equal((await call(mkEnv({ ETI_EXECUTION_TOKEN: undefined }), "/api/paper/status")).status, 401, "unconfigured token never authorises");
  for (const p of ["/api/paper/withdraw", "/api/paper/transfer", "/api/paper/live", "/api/paper"]) assert.equal((await call(env, p, "POST", {})).status, 404, p);
  assert.equal((await call(env, "/api/paper/status", "POST", {})).status, 405);
});
test("state storage is mandatory: without the KV binding paper trading is unavailable", async () => {
  const r = await call(mkEnv({ ETI_EXECUTION_LOG: undefined }), "/api/paper/status"); assert.equal(r.status, 503); assert.equal((await json(r)).error, "audit_log_not_configured");
});
test("status reports simulated mode, no live capability and no withdrawal permission", async () => {
  const b = await json(await call(mkEnv(), "/api/paper/status"));
  assert.equal(b.mode, "paper"); assert.equal(b.simulated, true); assert.equal(b.liveTradingAvailable, false); assert.equal(b.withdrawalPermissions, false); assert.deepEqual(b.safeguards, { engine: "in_process", externalRiskGateway: false }); assert.equal(b.equity, 10000);
});
test("evaluate without execute is analysis-only and records unavailable data as an explicit abstention", async () => {
  const env = mkEnv(), res = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", strategy: "intraday" }), b = await json(res);
  assert.ok([200, 503].includes(res.status));
  assert.equal(b.executed, false); assert.equal(b.event, null); assert.equal(b.submitsOrder, false);
  if (b.plan) assert.ok(["BUY", "SELL", "HOLD", "REJECTED", "DATA_UNRELIABLE"].includes(b.plan.decision));
  else assert.equal(b.decision, "DATA_UNRELIABLE");
  assert.deepEqual(world.externalCalls, []);
  assert.equal((await json(await call(env, "/api/paper/status"))).openPositions.length, 0);
});
test("generic paper auto-execution is retired and cannot create new positions", async () => {
  const env = mkEnv();
  const r = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", strategy: "intraday", execute: true });
  assert.equal(r.status, 403);
  assert.equal((await json(r)).error, "legacy_autonomous_trader_retired");
  assert.equal((await json(await call(env, "/api/paper/status"))).openPositions.length, 0);
  assert.deepEqual(world.externalCalls, []);
});
test("repeated generic paper auto-execution requests remain retired", async () => {
  const env = mkEnv();
  const first = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", execute: true });
  const second = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", execute: true });
  assert.equal(first.status, 403); assert.equal(second.status, 403);
  assert.equal((await json(await call(env, "/api/paper/status"))).openPositions.length, 0);
});
test("retired generic paper execution cannot be re-enabled by quantity configuration", async () => {
  const env = mkEnv({ ETI_MAX_ORDER_QUANTITY: "0.000001" });
  const r = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", execute: true });
  assert.equal(r.status, 403);
  assert.equal((await json(r)).error, "legacy_autonomous_trader_retired");
  assert.equal((await json(await call(env, "/api/paper/status"))).openPositions.length, 0);
});
test("kill switches remain operational while generic paper entries stay retired", async () => {
  const env = mkEnv();
  const kill = await json(await call(env, "/api/paper/kill", "POST", { on: true }));
  assert.equal(kill.killSwitch, true);
  const blocked = await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", execute: true });
  assert.equal(blocked.status, 403);
  await call(env, "/api/paper/kill", "POST", { on: false });
  assert.equal((await json(await call(env, "/api/paper/status"))).killSwitch, false);
  assert.equal((await call(env, "/api/paper/kill", "POST", { on: "yes" })).status, 400);
});
test("input validation and read-only analysis data failure", async () => {
  const env = mkEnv();
  assert.equal((await call(env, "/api/paper/evaluate", "POST", { symbol: "bad!" })).status, 400);
  assert.equal((await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", strategy: "yolo" })).status, 400);
  assert.equal((await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT", execute: "yes" })).status, 400);
  assert.equal((await handlePaper(new Request("https://eti.test/api/paper/evaluate", { method: "POST", headers: { authorization: "Bearer " + TOKEN }, body: "{not json" }), env, { now: () => NOW, fetchImpl })).status, 400);
  const down = await handlePaper(new Request("https://eti.test/api/paper/evaluate", { method: "POST", headers: { authorization: "Bearer " + TOKEN, "content-type": "application/json" }, body: JSON.stringify({ symbol: "XAUUSDT" }) }), env, { now: () => NOW, fetchImpl: (async () => { throw new TypeError("down"); }) as any });
  assert.equal(down.status, 503);
  assert.equal((await json(down)).decision, "DATA_UNRELIABLE");
});
const minute = (t: number, o: number, h: number, l: number, c: number) => [t, String(o), String(h), String(l), String(c), "10", 0, "0", 1, "0", "0", "0"];
test("tick applies closed 1m bars once: a TPSL exit closes the trade, feeds performance, and a repeat tick is a no-op", async () => {
  const env = mkEnv(), o = await openOnce(env); assert.equal(o.executed, true);
  const pos = (await json(await call(env, "/api/paper/status"))).openPositions[0], t0 = Math.ceil(pos.openedAt / 60000) * 60000;
  world.clock = t0 + 10 * 60000;
  world.minuteOverride = iv => (iv === "1m" ? [minute(t0 - 60000, PX, 999, 1, PX) /* pre-fill bar: must be ignored */, minute(t0, PX, PX * 1.012, PX - 0.1, PX * 1.011), minute(t0 + 60000, PX * 1.011, PX * 1.011, PX * 0.99, PX), minute(t0 + 9 * 60000, 100, 100, 100, 100)] : null);
  const tick = await json(await call(env, "/api/paper/tick", "POST", { symbol: "XAUUSDT" }));
  assert.deepEqual(tick.events.map((e: any) => e.type).slice(-2), ["TPSL", "CLOSED"]); assert.equal(tick.position, null); assert.equal(tick.barsPending, 3, "pre-fill bar excluded; processing stops once the position closes");
  const st = await json(await call(env, "/api/paper/status")); assert.equal(st.openPositions.length, 0); assert.equal(st.closedTrades, 1); assert.ok(st.equity > 10000, "the TPSL exit is a profit");
  const perf = await json(await call(env, "/api/paper/performance")); assert.equal(perf.trades, 1); assert.equal(perf.windows.all.status, "insufficient_sample"); assert.equal(perf.windows.all.winRate, null); assert.ok(perf.windows.all.winRateInterval95);
  const again = await json(await call(env, "/api/paper/tick", "POST", { symbol: "XAUUSDT" })); assert.deepEqual(again.events, []); assert.match(again.message, /No open paper position/);
});
test("tick does not re-apply bars already processed, and a position that survives keeps its progress", async () => {
  const env = mkEnv(); await openOnce(env);
  const pos = (await json(await call(env, "/api/paper/status"))).openPositions[0], t0 = Math.ceil(pos.openedAt / 60000) * 60000;
  world.clock = t0 + 5 * 60000; world.minuteOverride = iv => (iv === "1m" ? [minute(t0, PX, PX + 0.3, PX - 0.1, PX + 0.1), minute(t0 + 60000, PX + 0.1, PX + 0.3, PX - 0.05, PX + 0.2)] : null);
  const a = await json(await call(env, "/api/paper/tick", "POST", { symbol: "XAUUSDT" })); assert.equal(a.barsPending, 2); assert.equal(a.position.lastBarTs, t0 + 120000);
  const b = await json(await call(env, "/api/paper/tick", "POST", { symbol: "XAUUSDT" })); assert.equal(b.barsPending, 0); assert.deepEqual(b.events, []);
});
test("tick for a symbol with no position, and with market data down, behaves safely", async () => {
  const env = mkEnv(); assert.match((await json(await call(env, "/api/paper/tick", "POST", { symbol: "GBPUSDUSDT" }))).message, /No open paper position/);
  await openOnce(env); globalThis.fetch = (async () => { throw new TypeError("down"); }) as any;
  const r = await handlePaper(new Request("https://eti.test/api/paper/tick", { method: "POST", headers: { authorization: "Bearer " + TOKEN }, body: JSON.stringify({ symbol: "XAUUSDT" }) }), env, { now: () => world.clock, fetchImpl: (async () => { throw new TypeError("down"); }) as any });
  assert.equal(r.status, 503); assert.equal((await json(await call(env, "/api/paper/status"))).openPositions.length, 1, "position untouched when data is unavailable");
});
test("the Worker router serves /api/paper/* and keeps it behind auth", async () => {
  const kv = fakeKV(), env: any = { ETI_EXECUTION_TOKEN: TOKEN, ETI_EXECUTION_LOG: kv };
  assert.equal((await worker.fetch(new Request("https://eti.test/api/paper/status"), env)).status, 401);
  assert.equal((await worker.fetch(new Request("https://eti.test/api/paper/status", { headers: { authorization: "Bearer " + TOKEN } }), env)).status, 200);
});

// ---- parameter registry API ----
const recommendation = (name: string) => ({ challenger: { name }, promotion: { decision: "RECOMMEND_PROMOTION_PENDING_HUMAN_APPROVAL", reasons: [], autoApplied: false }, oosChallenger: { meanR: 0.3, trades: 40, bootstrap: { low95: 0.1 }, report: { maxDrawdownPct: 3 } }, oosChampion: {}, folds: [], caveats: [] });
test("params API: auth required, defaults to the built-in champion, no live/risk fields", async () => {
  const env = mkEnv();
  assert.equal((await call(env, "/api/paper/params", "GET", undefined, null)).status, 401);
  const g = await json(await call(env, "/api/paper/params"));
  assert.equal(g.champion.name, "default"); assert.equal(g.champion.approvedBy, "system-default");
  assert.equal((await call(env, "/api/paper/params", "POST", {})).status, 405);
});
test("params API: propose resolves candidates server-side; promotion needs a named human; rollback restores", async () => {
  const env = mkEnv();
  assert.equal((await call(env, "/api/paper/params/propose", "POST", { name: "evil", result: recommendation("evil") })).status, 400);
  assert.equal((await call(env, "/api/paper/params/propose", "POST", { name: "default", result: recommendation("default") })).status, 400);
  assert.equal((await call(env, "/api/paper/params/propose", "POST", { name: "tight_rr2", result: recommendation("other") })).status, 400);
  const bad = await call(env, "/api/paper/params/propose", "POST", { name: "tight_rr2", result: { ...recommendation("tight_rr2"), promotion: { decision: "KEEP_CHAMPION", reasons: [], autoApplied: false } } });
  assert.equal(bad.status, 409);
  const p = await json(await call(env, "/api/paper/params/propose", "POST", { name: "tight_rr2", result: recommendation("tight_rr2") }));
  assert.deepEqual(p.proposed.tighten, { minRiskReward: 2 }); assert.equal(p.champion.name, "default");
  for (const who of [undefined, "", "claude", "AI"]) assert.equal((await call(env, "/api/paper/params/promote", "POST", { id: p.proposed.id, approver: who })).status, 409);
  assert.equal((await call(env, "/api/paper/params/promote", "POST", { id: "x", approver: "Kyle" })).status, 400);
  const pr = await json(await call(env, "/api/paper/params/promote", "POST", { id: p.proposed.id, approver: "Kyle" })); assert.equal(pr.champion.name, "tight_rr2");
  const rb = await json(await call(env, "/api/paper/params/rollback", "POST", { reason: "test" })); assert.equal(rb.champion.name, "default");
  assert.equal((await call(mkEnv(), "/api/paper/params/rollback", "POST", {})).status, 409); // nothing approved to return to
});
test("evaluate uses the champion parameters and reports their version; an unreadable registry fails closed", async () => {
  const env = mkEnv(); let b = await json(await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT" })); assert.deepEqual(b.parameters, { version: 1, name: "default" });
  const p = await json(await call(env, "/api/paper/params/propose", "POST", { name: "tight_rr2_5", result: recommendation("tight_rr2_5") }));
  await call(env, "/api/paper/params/promote", "POST", { id: p.proposed.id, approver: "Kyle" });
  b = await json(await call(env, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT" })); assert.equal(b.parameters.name, "tight_rr2_5");
  const broken = mkEnv(); const kv = broken.ETI_EXECUTION_LOG as any, realGet = kv.get; kv.get = async (k: string) => { if (k === "algo:params:v1") throw new Error("kv down"); return realGet(k); };
  const r = await call(broken, "/api/paper/evaluate", "POST", { symbol: "XAUUSDT" }); assert.equal(r.status, 503); assert.equal((await json(r)).error, "params_unavailable");
});
