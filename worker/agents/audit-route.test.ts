import test from "node:test";
import assert from "node:assert/strict";
import { withAgents } from "./route.ts";

test("audit reads actionable decisions from D1, not only the KV fallback", async () => {
  const snapshot = { schema: "eti.analysis/1", id: "d1-only", symbol: "BTCUSDT", interval: "1h", generatedAt: new Date().toISOString(), reports: [], risk: null,
    decision: { action: "BUY", confidence: 0.7, proposal: { entry: 100, stop: 90, targets: [110, 120, 130] }, disagreements: [], vetoedBy: null } };
  let sql = "";
  const db = { prepare: (q: string) => { sql = q; return { bind: () => ({ run: async () => ({}), all: async () => ({ results: [{ payload_json: JSON.stringify(snapshot), created_at: 1, id: "d1-only" }] }) }) }; } };
  const kv = { get: async () => null, put: async () => {}, list: async () => ({ keys: [] }) };
  const realFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error("offline"); };
  try {
    const app = withAgents({ fetch: () => new Response("no", { status: 404 }) });
    const res = await app.fetch(new Request("https://eti.test/api/agents/audit", { headers: { authorization: "Bearer t" } }), { ETI_EXECUTION_TOKEN: "t", ETI_EXECUTION_LOG: kv, ETI_PORTFOLIO_DB: db } as any);
    const body: any = await res.json();
    assert.equal(res.status, 200);
    assert.equal(body.summary.decisions, 1);
    assert.match(sql, /action IN \('BUY', 'SELL'\)/);
    assert.ok(body.summary.notes.some((n: string) => n.includes("not scored")));
  } finally { globalThis.fetch = realFetch; }
});
