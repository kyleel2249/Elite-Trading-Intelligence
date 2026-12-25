import test from "node:test";
import assert from "node:assert/strict";
import { withAgents } from "./route.ts";

test("audit reads actionable decisions from D1, not only the KV fallback", async () => {
  const snapshot = { schema: "eti.analysis/1", id: "d1-only", symbol: "XAUUSDT", interval: "1h", generatedAt: new Date().toISOString(), reports: [], risk: null,
    decision: { action: "BUY", confidence: 0.7, proposal: { entry: 100, stop: 90, targets: [110, 120, 130] }, disagreements: [], vetoedBy: null } };
  let sql = "";
  const db = { prepare: (q: string) => { sql = q; return { bind: () => ({ run: async () => ({}), all: async () => ({ results: [{ payload_json: JSON.stringify(snapshot), created_at: 1, id: "d1-only" }] }) }) }; } };
  const kv = { get: async () => null, put: async () => {}, list: async () => ({ keys: [] }) };
  const realFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("offline"); };
  try {
    const app = withAgents({ fetch: () => new Response("no", { status: 404 }) });
    const res = await app.fetch(new Request("https://eti.test/api/agents/audit", { headers: { authorization: "Bearer t" } }), { ETI_EXECUTION_TOKEN: "t", ETI_EXECUTION_LOG: kv, ETI_AGENT_DB: db } as any);
    const body: any = await res.json();
    assert.equal(res.status, 200);
    assert.equal(body.summary.decisions, 1);
    assert.match(sql, /action IN \('BUY', 'SELL'\)/);
    assert.ok(body.summary.notes.some((n: string) => n.includes("not scored")));
  } finally { globalThis.fetch = realFetch; }
});

test("agent decision, insight and outcome APIs reject retired portfolio symbols", async () => {
  let writes = 0;
  const db = { prepare: () => ({ bind: () => ({ run: async () => { writes++; return { meta: { changes: 1 } }; }, all: async () => ({ results: [] }) }) }) };
  const kv = { get: async () => null, put: async () => {}, list: async () => ({ keys: [] }) };
  const app = withAgents({ fetch: () => new Response("no", { status: 404 }) });
  const env = { ETI_EXECUTION_TOKEN: "t", ETI_OPEN_TRADING: "true", ETI_AGENT_DB: db, ETI_EXECUTION_LOG: kv } as any;
  const insights = await app.fetch(new Request("https://eti.test/api/agents/insights?symbol=BTCUSDT"), env);
  const decisions = await app.fetch(new Request("https://eti.test/api/agents/decisions?symbol=BTCUSDT"), env);
  const outcomes = await app.fetch(new Request("https://eti.test/api/agents/outcomes", {
    method: "POST", headers: { authorization: "Bearer t", "content-type": "application/json" },
    body: JSON.stringify({ eventId: "event-12345678", decisionId: "decision-12345678", occurredAt: new Date().toISOString(), symbol: "BTCUSDT", venue: "bitget", status: "filled" }),
  }), env);
  assert.equal(insights.status, 403);
  assert.equal(decisions.status, 403);
  assert.equal(outcomes.status, 403);
  assert.equal(writes, 0);
});
