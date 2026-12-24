import test from "node:test";
import assert from "node:assert/strict";
import { reportBody, inSession, REPORT_TYPES } from "./trade-desk/reports.ts";
import { REPORTS_JS } from "./trade-desk/reports-ui.ts";
const at = Date.parse("2026-12-24T09:00:00Z");
const t: any = { ref: "T1", venue: "ETI Paper", symbol: "BTCUSDT", side: "buy", entry: 1, exit: 2, qty: 1, openedAt: at, closedAt: at + 60000, gross: 1, fees: 0, funding: null, net: 1, agent: "Scalping bot", strategy: "scalping", reason: "target" };
const base = { from: at - 3600000, to: at + 3600000, trades: [t], decisions: [], rejected: [], records: [], warnings: [] };

test("every report type builds, filters and keeps the trade reference", () => {
  for (const type of Object.keys(REPORT_TYPES)) assert.ok(reportBody({ ...base, type, ref: "T1" }).includes("Period") || type === "trade");
  assert.match(reportBody({ ...base, type: "scalping" }), /ref T1[\s\S]*net P&L 1\.0000[\s\S]*none stored/);
  assert.match(reportBody({ ...base, type: "day_trading" }), /No closed trades/);
});
test("sessions follow daylight saving and the page script parses", () => {
  assert.ok(inSession(at, "london") && !inSession(at, "new_york"));
  assert.ok(inSession(Date.parse("2026-07-01T07:30:00Z"), "london"));
  new Function(REPORTS_JS);
});
