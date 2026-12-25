import test from "node:test";
import assert from "node:assert/strict";
import { executionBase, handleTestnetExecute, sizeFor } from "./algo/testnet-api.ts";
import { series } from "./algo/fixtures.ts";
import { bybitCompat } from "./test-support/bybit-compat.ts";

const TOKEN = "t".repeat(40), NOW = Date.UTC(2026, 10, 9, 12, 0, 0);
const MS: Record<string, number> = { "1m": 60000, "5m": 300000, "15m": 900000, "30m": 1800000, "1h": 3600000, "4h": 14400000, "1d": 86400000, "1w": 604800000 };
const mk = (drift: number) => { const px = series(300, { drift, noise: 0.35, seed: 7, stepMs: 900000, end: 0 }).at(-1)![4]; return { drift, px }; };
function world(drift = 0.25, acct: any = { environment: "paper", halted: false }, signal: { status: number; body: any } = { status: 200, body: { status: "filled", protective: [{}, {}, {}] } }, reach = true) {
  const { px } = mk(drift), calls: { url: string; init?: RequestInit }[] = [];
  const fetchImpl = bybitCompat((async (input: any, init?: any) => {
    const u = new URL(String(input)); calls.push({ url: String(input), init });
    if (u.host === "api.test") {
      if (!reach) throw new TypeError("refused");
      if (u.pathname.startsWith("/api/execution/accounts/")) return new Response(JSON.stringify(acct), { status: acct ? 200 : 404 });
      if (u.pathname === "/api/execution/signals") return new Response(JSON.stringify(signal.body), { status: signal.status });
    }
    if (u.pathname.includes("klines")) { const st = MS[u.searchParams.get("interval") || "1h"]; return new Response(JSON.stringify(series(300, { drift, noise: 0.35, seed: 7, stepMs: st, end: NOW - st * 0.5 }).map(k => [k[0], String(k[1]), String(k[2]), String(k[3]), String(k[4]), String(k[5]), 0, "0", 1, "0", "0", "0"]))); }
    if (u.pathname.includes("depth")) return new Response(JSON.stringify({ lastUpdateId: 1, bids: Array.from({ length: 50 }, (_, i) => [String(px - 0.01 - i * 0.01), "50"]), asks: Array.from({ length: 50 }, (_, i) => [String(px + 0.01 + i * 0.01), "50"]) }));
    return new Response("x", { status: 500 });
  }) as typeof fetch);
  return { fetchImpl, calls };
}
const kv = () => { const m = new Map<string, string>(); return { get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, list: async (o: { prefix: string }) => ({ keys: [...m.keys()].filter((k) => k.startsWith(o.prefix)).sort().map((name) => ({ name })), list_complete: true }) }; };
const envOf = (o: any = {}) => ({ ETI_EXECUTION_TOKEN: TOKEN, ETI_EXECUTION_API_URL: "https://api.test/", ETI_EXECUTION_API_TOKEN: "gate", ETI_EXECUTION_LOG: kv(), ETI_ROUND_TRIP_COST_BPS: "0", ...o }) as any;
const req = (body: unknown, o: { token?: string | null; method?: string } = {}) => new Request("https://eti.test/api/omnisignal/execute", { method: o.method ?? "POST", headers: { "content-type": "application/json", ...(o.token === null ? {} : { authorization: "Bearer " + (o.token ?? TOKEN) }) }, body: body === undefined || (o.method ?? "POST") === "GET" ? undefined : JSON.stringify(body) });
const good = { symbol: "XAUUSDT", strategy: "intraday", accountId: "acct1", riskUsd: 50, maxNotionalUsd: 5000 };
const realFetch = globalThis.fetch; test.afterEach(() => { globalThis.fetch = realFetch; });
const run = (r: Request, env: any, w: ReturnType<typeof world>) => { globalThis.fetch = w.fetchImpl; return handleTestnetExecute(r, env, { fetchImpl: w.fetchImpl, now: () => NOW }); };
const j = async (r: Response) => r.json() as Promise<any>;

test("sizeFor: smaller of risk-based and notional-capped, zero on bad input", () => {
  assert.equal(sizeFor(100, 99, 50, 1e9), 50); assert.equal(sizeFor(100, 99, 50, 1000), 10);
  for (const [e, s, r, n] of [[100, 101, 50, 1000], [0, -1, 50, 1000], [100, 99, 0, 1000], [100, 99, 50, 0], [NaN, 1, 1, 1]]) assert.equal(sizeFor(e, s, r, n), 0);
});
test("executionBase is the optional Python engine origin and nothing else", () => {
  assert.equal(executionBase({ ETI_EXECUTION_API_URL: "https://x.test/y" } as any), "https://x.test");
  assert.equal(executionBase({} as any), null);
});
test("guards: auth, method, kill switch, bad input, missing config", async () => {
  const w = world();
  assert.equal((await run(req(good, { token: null }), envOf(), w)).status, 401);
  assert.equal((await run(req(good, { token: "x".repeat(40) }), envOf(), w)).status, 401);
  assert.equal((await run(req(good, { method: "GET" }), envOf(), w)).status, 405);
  assert.equal((await run(req(good), envOf({ ETI_KILL_SWITCH: "true" }), w)).status, 423);
  for (const bad of [undefined, { ...good, symbol: "x" }, { ...good, strategy: "bogus" }, { ...good, accountId: "a b" }, { ...good, riskUsd: 0 }, { ...good, maxNotionalUsd: -1 }, { ...good, riskUsd: "5" }]) assert.equal((await run(req(bad), envOf(), w)).status, 400);
  assert.equal(w.calls.filter(c => c.url.includes("/signals")).length, 0);
});
test("the standalone Omnisignal testnet executor is retired after authentication and input validation", async () => {
  const w = world();
  const valid = await run(req(good), envOf(), w);
  assert.equal(valid.status, 410);
  const body = await j(valid); assert.equal(body.error, "legacy_testnet_executor_retired"); assert.equal(body.submitsOrder, false);
  assert.equal(w.calls.length, 0, "retired execution does not request market data or contact the Python execution API");
  assert.equal((await run(req(good, { token: null }), envOf(), w)).status, 401);
  assert.equal((await run(req(good, { method: "GET" }), envOf(), w)).status, 405);
  assert.equal((await run(req(good), envOf({ ETI_KILL_SWITCH: "true" }), w)).status, 423);
  assert.equal((await run(req({ ...good, symbol: "x" }), envOf(), w)).status, 400);
});
