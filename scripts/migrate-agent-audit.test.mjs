import test from "node:test";
import assert from "node:assert/strict";
import { buildInsert, buildVerify, queryResults } from "./migrate-agent-audit.mjs";

test("agent decision migration uses a bounded, parameterized insert", () => {
  const row = { id: "decision-1", created_at: 100, symbol: "XAUUSDT", interval: "15m", provider: "bybit", action: "BUY", confidence: 0.8, executed: 0, payload_json: "{}" };
  const q = buildInsert("eti_agent_decisions", ["id","created_at","symbol","interval","provider","action","confidence","executed","payload_json"], row);
  assert.match(q.sql, /^INSERT OR IGNORE INTO eti_agent_decisions/);
  assert.equal(q.params.length, 9);
  assert.deepEqual(q.params.slice(0, 3), ["decision-1", 100, "XAUUSDT"]);
});

test("agent outcome migration preserves nullable exchange fields and verifies by immutable key", () => {
  const row = { event_id: "event-12345678", decision_id: "decision-12345678", occurred_at: 100, recorded_at: 110, symbol: "GBPUSDUSDT", venue: "bitget", status: "filled", order_id: null, quantity: 1, average_fill_price: 1.25, net_pnl: 2, fees: 0.1, funding: 0, slippage_bps: null, payload_json: "{}" };
  const columns = ["event_id","decision_id","occurred_at","recorded_at","symbol","venue","status","order_id","quantity","average_fill_price","net_pnl","fees","funding","slippage_bps","payload_json"];
  const insert = buildInsert("eti_agent_outcomes", columns, row);
  const verify = buildVerify("eti_agent_outcomes", "event_id", [row]);
  assert.equal(insert.params.length, 15);
  assert.equal(insert.params[7], null);
  assert.equal(insert.params[13], null);
  assert.deepEqual(verify.params, ["event-12345678"]);
  assert.match(verify.sql, /event_id IN \(\?\)/);
});

test("migration refuses malformed Cloudflare D1 result envelopes", () => {
  assert.throws(() => queryResults({ success: false, errors: [{ message: "no" }] }));
  assert.throws(() => queryResults({ success: true, result: [] }));
  assert.deepEqual(queryResults({ success: true, result: [{ success: true, results: [{ count: 1 }] }] }), [{ count: 1 }]);
});
