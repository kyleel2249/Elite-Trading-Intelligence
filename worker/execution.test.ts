import test from "node:test";
import assert from "node:assert/strict";
import { readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { executionStatus, handleExecution, type ExecutionEnv } from "./execution.ts";
import { internalRequest } from "./auth/internal.ts";
import { releaseReservation, reserveOrder, type OrderFacts } from "./safeguards.ts";

const TOKEN = "t".repeat(40), NOW = 1_900_000_000_000;
class KV {
  m = new Map<string, string>();
  async get(k: string) { return this.m.get(k) ?? null; }
  async put(k: string, v: string) { this.m.set(k, v); }
  async delete(k: string) { this.m.delete(k); }
  async list(o: { prefix: string; limit?: number }) { return { keys: [...this.m.keys()].filter(k => k.startsWith(o.prefix)).sort().slice(0, o.limit ?? 1000).map(name => ({ name })), list_complete: true }; }
  keys(prefix: string) { return [...this.m.keys()].filter(k => k.startsWith(prefix)); }
}
const mkEnv = (o: Record<string, unknown> = {}) => {
  const kv = new KV();
  return { env: { ETI_EXECUTION_TOKEN: TOKEN, ETI_EXECUTION_LOG: kv as any, ETI_READINESS_GATE: "off", ETI_PAPER_START_BALANCE: "10000", ETI_MAX_ORDER_QUANTITY: "100", ...o } as ExecutionEnv, kv };
};
let counter = 0;
const newId = () => "eti-order-" + String(++counter).padStart(5, "0");
const manualSource = { actorType: "manual_user", actorId: "gold_day_long", sourceName: "unit test", strategyId: "intraday" };
const order = (o: Record<string, unknown> = {}) => ({
  broker: "eti_paper", symbol: "XAUUSDT", side: "buy", type: "market", quantity: 0.01, strategyId: "intraday", interval: "15m",
  clientOrderId: newId(), riskConfirmed: true, executionSource: manualSource, ...o,
});
const deps: any = { now: () => NOW, priceOf: async () => 100, fetchImpl: async () => new Response("{}", { status: 200 }) };
const post = (env: ExecutionEnv, body: unknown, path = "/api/orders", token: string | null = TOKEN) =>
  handleExecution(new Request("https://e.test" + path, { method: "POST", headers: { "content-type": "application/json", ...(token ? { authorization: "Bearer " + token } : {}) }, body: typeof body === "string" ? body : JSON.stringify(body) }), env, deps);
const history = (env: ExecutionEnv, qs = "") => handleExecution(new Request("https://e.test/api/execution/history" + qs, { headers: { authorization: "Bearer " + TOKEN } }), env, deps);
const postInternal = (env: ExecutionEnv, body: unknown, path = "/api/orders") =>
  handleExecution(internalRequest("https://e.internal" + path, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) }), env, deps);

test("execution status reports Bitget live readiness and no external risk gateway", () => {
  const { env } = mkEnv({ ETI_LIVE_TRADING_ENABLED: "true" });
  const status: any = executionStatus(env);
  assert.equal(status.external_risk_gateway, false);
  assert.equal(status.bitget_live_enabled, false);
  assert.equal(status.live_trading_available, false);
  assert.equal(status.bitget_configured, false);
  assert.equal(status.withdrawal_permissions, false);
});

test("only the three fixed portfolio contracts can receive new exposure", async () => {
  for (const symbol of ["BTCUSDT", "ETHUSDT", "SOLUSDT", "USDJPYUSDT", "AAPL"]) {
    const { env, kv } = mkEnv();
    const r = await post(env, order({ symbol }));
    const body: any = await r.json();
    assert.equal(r.status, 403, symbol);
    assert.equal(body.error, "portfolio_not_enabled", symbol);
    assert.equal(body.broker_contacted, false);
    assert.equal(kv.keys("reject:").length, 1);
  }
});

test("legacy Binance and Alpaca new entries are retired; close-only handling remains separate", async () => {
  for (const broker of ["binance", "alpaca"]) {
    const { env, kv } = mkEnv();
    const r = await post(env, order({ broker }));
    const body: any = await r.json();
    assert.equal(r.status, 410, broker);
    assert.equal(body.error, "legacy_broker_entries_retired");
    assert.equal(body.broker_contacted, false);
    assert.equal(kv.keys("reject:").length, 1);
  }
});

test("automated entries must match the exact agent, portfolio, side and strategy assignment", async () => {
  const { env } = mkEnv();
  const wrongSide = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_scalper_short", sourceName: "Gold scalper", strategyId: "intraday" }, strategyId: "intraday", side: "buy", interval: "1m" }));
  assert.equal(wrongSide.status, 403);
  assert.equal(((await wrongSide.json()) as any).error, "trading_agent_assignment_mismatch");
  const wrongPair = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, strategyId: "intraday", symbol: "GBPUSDUSDT", interval: "15m" }));
  assert.equal(wrongPair.status, 403);
  const wrongStrategy = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "swing" }, strategyId: "swing", interval: "15m" }));
  assert.equal(wrongStrategy.status, 403);
  const missingTimeframe = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, strategyId: "intraday", interval: undefined }));
  assert.equal(missingTimeframe.status, 403);
  const wrongTimeframe = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, strategyId: "intraday", interval: "1m" }));
  assert.equal(wrongTimeframe.status, 403);
  const accepted = await postInternal(env, order({ executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, strategyId: "intraday", interval: "15m" }));
  assert.equal(accepted.status, 201);
  const body: any = await accepted.json();
  assert.equal(body.mode, "internal_paper");
  assert.equal(body.executionSource.actorId, "gold_day_long");
  assert.equal(body.exchangeOrderPlaced, false);
});

test("Bitget live entries fail closed until live flag, egress and credentials are ready", async () => {
  const { env } = mkEnv();
  const live = order({ broker: "bitget", bitgetMarket: "usdt-futures", clientOrderId: "eti0123456789abcdef", liveConfirmed: true, strategyId: "intraday",
    executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, interval: "15m" });
  const r = await post(env, live, "/api/orders/live");
  const body: any = await r.json();
  assert.notEqual(r.status, 201, "live execution must remain fail-closed until all Bitget gates are enabled");
  assert.equal(body.broker_contacted, false);
});

test("kill switch, auth, method and audit-log checks fail closed before execution", async () => {
  const killed = mkEnv({ ETI_KILL_SWITCH: "true" });
  assert.equal((await post(killed.env, order())).status, 423);
  const open = mkEnv();
  assert.equal((await post(open.env, order(), "/api/orders", null)).status, 401);
  assert.equal((await post(open.env, order(), "/api/orders", "x".repeat(40))).status, 401);
  assert.equal((await handleExecution(new Request("https://e.test/api/orders"), open.env)).status, 405);
  assert.equal((await post({ ...open.env, ETI_EXECUTION_LOG: undefined }, order())).status, 503);
  assert.equal((await post(open.env, "{not json")).status, 400);
});

test("internal paper client-order IDs are idempotent and history is auditable", async () => {
  const { env, kv } = mkEnv({ ETI_DUPLICATE_WINDOW_SECONDS: "0" });
  const first = order({ clientOrderId: "paper-order-0001" });
  const accepted = await post(env, first);
  assert.equal(accepted.status, 201);
  const duplicate = await post(env, first);
  assert.equal(duplicate.status, 409);
  assert.equal(((await duplicate.json()) as any).error, "duplicate_client_order_id");
  const next = await post(env, order({ clientOrderId: "paper-order-0002" }));
  assert.equal(next.status, 201);
  const records: any = await (await history(env)).json();
  assert.equal(records.records.length, 3, "the rejected duplicate is retained in the audit history");
  assert.ok(records.records.every((r: any) => r.broker === "eti_paper" && r.environment === "internal_paper"));
  assert.equal((await history(env, "?limit=1").then(r => r.json()) as any).records.length, 1);
  assert.ok(kv.keys("exec:paper:rec:").length >= 2);
  assert.equal((await handleExecution(new Request("https://e.test/api/execution/history"), env)).status, 401);
});

test("reservation helper works on a KV without delete", async () => {
  const m = new Map<string, string>(), kv = { get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); } };
  const facts: OrderFacts = { broker: "bitget", symbol: "XAUUSDT", side: "buy", type: "market", quantity: 1, clientOrderId: "abcdefgh12", actorId: "gold_day_long" };
  const a = await reserveOrder(kv, facts, 60); assert.equal(a.ok, true);
  assert.equal((await reserveOrder(kv, facts, 60)).ok, false);
  await releaseReservation(kv, (a as any).reservation); assert.equal((await reserveOrder(kv, facts, 60)).ok, true);
});

test("execution source contains no external risk gateway or live broker hosts", () => {
  const walk = (d: string): string[] => readdirSync(d).flatMap((n) => { const p = join(d, n); return statSync(p).isDirectory() ? walk(p) : [p]; });
  const files = walk(new URL(".", import.meta.url).pathname).filter((p) => p.endsWith(".ts") && !p.endsWith(".test.ts"));
  for (const file of files.filter((x) => !x.endsWith("/safeguards.ts"))) {
    const text = readFileSync(file, "utf8");
    assert.ok(!/ETI_RISK_GATE|makeGatePreflight|riskGateConfigured|risk_gate_not_configured|live_without_risk_gate|risk-gateway\/preflight/i.test(text), file);
  }
  for (const file of ["execution.ts", "safeguards.ts", "futures.ts"]) {
    const text = readFileSync(new URL("./" + file, import.meta.url), "utf8");
    assert.ok(!/https:\/\/api\.alpaca\.markets|api\.binance\.com\/api\/v3\/order|ALPACA_LIVE|BINANCE_LIVE|ETI_LIVE_ACTIVATION|ETI_LIVE_MAX/.test(text), file);
  }
});

test("old deployment gateway settings are ignored and never contacted", async () => {
  const { env } = mkEnv({ ETI_RISK_GATE_URL: "https://gateway.invalid/preflight", ETI_RISK_GATE_TOKEN: "stale-token" } as any);
  const r = await post(env, order({ clientOrderId: "paper-order-legacy" }));
  assert.equal(r.status, 201);
  const status: any = await (await handleExecution(new Request("https://e.test/api/execution/status"), env)).json();
  assert.equal(status.external_risk_gateway, false);
  assert.equal(status.legacy_gateway_config_ignored, true);
});
