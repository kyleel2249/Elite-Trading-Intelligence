import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { internalRequest } from "./auth/internal.ts";
import { authenticate, isOperator } from "./auth/session.ts";
import { checkPublicLiveOrder } from "./public-limits.ts";
import { sqliteD1 } from "./portfolio/testing.ts";
import { AGENT_FLOOR_JS } from "./agents/floor.ts";
import { MemoryKV } from "./algo/kv.ts";

const order = (path: string, body: unknown, init: (url: string, o: RequestInit) => Request = (u, o) => new Request(u, o), headers: Record<string, string> = {}) =>
  init("https://x.test" + path, { method: "POST", headers: { "content-type": "application/json", ...headers }, body: JSON.stringify(body) });
const env = (extra: Record<string, unknown> = {}) => ({ ETI_EXECUTION_LOG: new MemoryKV(), ETI_OPEN_TRADING: "false", ...extra }) as any;

test("agents authenticate with no token; an outside request cannot pose as one", async () => {
  assert.equal((await authenticate(internalRequest("https://x.test/api/orders", { method: "POST" }), env())).agent, true);
  const spoof = new Request("https://x.test/api/orders", { method: "POST", headers: { "x-eti-agent": "true", authorization: "Bearer agent" } });
  const auth = await authenticate(spoof, env());
  assert.equal(auth.agent, undefined);
  assert.equal(auth.scopes.size, 0);
});

test("live orders: agents pass the auth gate without a token, anonymous callers do not", async () => {
  const body = { broker: "bitget", symbol: "XAUUSDT", side: "buy", type: "market", quantity: 0.01, clientOrderId: "agent-live-0001", riskConfirmed: true, executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, interval: "15m" };
  const agent = await entry.fetch(order("/api/orders/live", body, internalRequest), env());
  assert.ok(![401, 403].includes(agent.status), "agent got " + agent.status);
  assert.equal((await entry.fetch(order("/api/orders/live", body), env())).status, 401);
});

test("anonymous callers cannot execute through the agents or change auto-trade", async () => {
  assert.equal((await entry.fetch(order("/api/agents/execute", { execution: { broker: "bitget" } }), env())).status, 401);
  assert.equal((await entry.fetch(order("/api/autotrade", { action: "stop" }), env())).status, 401);
});

test("a demo session trades without a token but cannot touch live", async () => {
  const e = env({ ETI_AGENT_AUTOPILOT_ENABLED: "true", ETI_AGENT_AUTOPILOT_EXECUTION_MODE: "bitget_live" });
  const origin = { origin: "https://x.test" };
  const session = await entry.fetch(order("/api/auth/session", { environment: "paper" }, undefined, origin), e);
  assert.equal(session.status, 201);
  const headers = { ...origin, cookie: session.headers.get("set-cookie")!.split(";")[0] };
  const demo = { mode: "demo", symbols: ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"], styles: ["scalping", "day_trading"] };
  for (const body of [{ ...demo, action: "stop" }, { ...demo, action: "start" }, { ...demo, action: "start", mode: "live", confirm: "LIVE" }])
    assert.equal((await entry.fetch(order("/api/autotrade", body, undefined, headers), e)).status, 403);
  assert.equal((await entry.fetch(order("/api/agents/execute", { execution: { broker: "bitget" } }, undefined, headers), e)).status, 403);
});

test("open trading: no sign-in needed, operator functions stay closed", async () => {
  const e = env({ ETI_OPEN_TRADING: "true" });
  const stop = await entry.fetch(order("/api/autotrade", { action: "stop" }), e);
  assert.equal(stop.status, 200);
  const live = await entry.fetch(order("/api/orders/live", { broker: "bitget", symbol: "XAUUSDT", side: "buy", type: "market", quantity: 0.01, clientOrderId: "anonymous-live-0001", riskConfirmed: true }), e);
  assert.equal(live.status, 403, "anonymous callers cannot submit a new live order without an operator session");
  const auth = await authenticate(new Request("https://x.test/"), e);
  assert.equal(isOperator(auth), false);
  assert.equal((await entry.fetch(order("/api/auth/rotate", {}), e)).status, 401);
});

test("public live orders are limited using the Worker's own price", async () => {
  const e = env(), price = async () => 100_000;
  const base = { broker: "bitget", bitgetMarket: "usdt-futures", symbol: "XAUUSDT", side: "buy", type: "market", leverage: 1, referencePrice: 1 };
  const tooBig = await checkPublicLiveOrder(e, { ...base, quantity: 1 }, 0, price);
  assert.equal(!tooBig.ok && tooBig.error, "public_notional_limit");
  const lowLimit = await checkPublicLiveOrder(e, { ...base, side: "sell", type: "limit", limitPrice: 1, quantity: 1 }, 0, price);
  assert.equal(lowLimit.ok, false);
  const geared = await checkPublicLiveOrder(e, { ...base, quantity: 0.0005, leverage: 50 }, 0, price);
  assert.equal(!geared.ok && geared.error, "public_leverage_limit");
  const fine = await checkPublicLiveOrder(e, { ...base, quantity: 0.0005 }, 0, price);
  assert.equal(fine.ok && fine.body.referencePrice, 100_000);
  const daily = await checkPublicLiveOrder(env({ ETI_PUBLIC_MAX_LIVE_ORDERS_PER_DAY: "0" }), { ...base, quantity: 0.0005 }, 0, price);
  assert.equal(!daily.ok && daily.error, "public_daily_limit");
});

test("parallel public orders cannot exceed the daily cap", async () => {
  const db = sqliteD1();
  await db.prepare("CREATE TABLE eti_execution_locks (lock_key TEXT PRIMARY KEY, owner TEXT NOT NULL, acquired_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)").run();
  const e = { ...env({ ETI_PUBLIC_MAX_LIVE_ORDERS_PER_DAY: "3" }), ETI_PORTFOLIO_DB: db }, price = async () => 100_000;
  const body = { broker: "bitget", bitgetMarket: "usdt-futures", symbol: "XAUUSDT", side: "buy", type: "market", leverage: 1, quantity: 0.0005 };
  const results = await Promise.all(Array.from({ length: 10 }, () => checkPublicLiveOrder(e, body, 1_000, price)));
  assert.equal(results.filter((r) => r.ok).length, 3);
  assert.ok(results.every((r) => r.ok || r.error === "public_daily_limit"));
});

test("the agent pages allow the floor's own files", async () => {
  const res = await entry.fetch(new Request("https://x.test/agents"), env());
  const csp = res.headers.get("content-security-policy") ?? "";
  assert.match(csp, /script-src 'self'/);
  assert.match(csp, /style-src 'self'/);
  for (const path of ["/", "/terminal", "/pro"]) assert.match(await (await entry.fetch(new Request("https://x.test" + path), env())).text(), /agent-floor\.js/);
  const agentsPage = await (await entry.fetch(new Request("https://x.test/agents"), env())).text();
  assert.match(agentsPage, /read-only roster/);
  assert.doesNotMatch(agentsPage, /<button|<input|api\/agents\/execute/i);
});

test("the agent floor script parses and is served", async () => {
  assert.doesNotThrow(() => new Function(AGENT_FLOOR_JS));
  const res = await entry.fetch(new Request("https://x.test/agent-floor.js"), env());
  assert.equal(res.status, 200);
});
