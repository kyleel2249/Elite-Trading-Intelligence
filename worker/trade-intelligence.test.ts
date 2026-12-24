import test from "node:test";
import assert from "node:assert/strict";
import { buildReport, saveReports, listReports, engineHealth } from "./trade-desk/intelligence.ts";
import { INTELLIGENCE_JS } from "./trade-desk/intelligence-ui.ts";

const cycle = { at: "2026-12-24T10:00:00.000Z", tradingStyle: "day_trading", interval: "15m", mode: "internal_paper_only" };
function memory() {
  const m = new Map<string, string>();
  return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => void m.set(k, v),
    list: async ({ prefix }: { prefix: string }) => ({ keys: [...m.keys()].filter((k) => k.startsWith(prefix)).sort().map((name) => ({ name })), list_complete: true }) };
}

test("rejection is explained and unrecorded evidence is never invented", () => {
  const r = buildReport({ symbol: "BTCUSDT", status: "no_trade", reason: "liquidity_fvg_gate_not_met", action: "WAIT" }, cycle, { liquidity: { autopilotEligible: false, precision: null, blocks: ["x"] } });
  assert.equal(r.verdict, "no_opportunity");
  assert.ok(r.rejections.includes("Breakout not confirmed"));
  assert.equal(r.sections[1].checks[0].state, "missing");
});
test("analysis outage is an engine fault, not a quiet market", () => {
  const r = buildReport({ symbol: "BTCUSDT", status: "no_trade", reason: "agent_analysis_unavailable" }, cycle);
  assert.equal(r.verdict, "engine_fault");
  assert.ok(r.rejections.includes("Insufficient market data"));
});
test("reports round-trip and trades are listed separately", async () => {
  const kv = memory();
  await saveReports(kv, { ...cycle, outcomes: [{ symbol: "BTCUSDT", status: "paper_order_submitted", action: "BUY" }] }, new Map([["BTCUSDT", { execution: { ok: true } }]]));
  assert.equal((await listReports(kv, "demo", { verdict: "traded" })).reports.length, 1);
  assert.equal((await listReports(kv, "live")).reports.length, 0);
  assert.equal((await engineHealth(kv)).state, "never_run");
});
test("page script parses", () => { new Function(INTELLIGENCE_JS); });
