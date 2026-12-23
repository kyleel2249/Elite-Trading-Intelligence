import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { internalRequest } from "./auth/internal.ts";
import { authenticate } from "./auth/session.ts";
import { AGENT_FLOOR_JS } from "./agents/floor.ts";
import { MemoryKV } from "./algo/kv.ts";

const order = (path: string, body: unknown, init: (url: string, o: RequestInit) => Request = (u, o) => new Request(u, o), headers: Record<string, string> = {}) =>
  init("https://x.test" + path, { method: "POST", headers: { "content-type": "application/json", ...headers }, body: JSON.stringify(body) });
const env = (extra: Record<string, unknown> = {}) => ({ ETI_EXECUTION_LOG: new MemoryKV(), ...extra }) as any;

test("agents authenticate with no token; an outside request cannot pose as one", async () => {
  assert.equal((await authenticate(internalRequest("https://x.test/api/orders", { method: "POST" }), env())).agent, true);
  const spoof = new Request("https://x.test/api/orders", { method: "POST", headers: { "x-eti-agent": "true", authorization: "Bearer agent" } });
  const auth = await authenticate(spoof, env());
  assert.equal(auth.agent, undefined);
  assert.equal(auth.scopes.size, 0);
});

test("live orders: agents pass the auth gate without a token, anonymous callers do not", async () => {
  const body = { broker: "bitget" };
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
  const demo = { mode: "demo", symbols: ["BTCUSDT"], styles: ["day_trading"] };
  for (const body of [{ ...demo, action: "stop" }, { ...demo, action: "start" }, { ...demo, action: "start", mode: "live", confirm: "LIVE" }])
    assert.equal((await entry.fetch(order("/api/autotrade", body, undefined, headers), e)).status, 403);
  assert.equal((await entry.fetch(order("/api/agents/execute", { execution: { broker: "bitget" } }, undefined, headers), e)).status, 403);
});

test("the agent floor script parses and is served", async () => {
  assert.doesNotThrow(() => new Function(AGENT_FLOOR_JS));
  const res = await entry.fetch(new Request("https://x.test/agent-floor.js"), env());
  assert.equal(res.status, 200);
});
