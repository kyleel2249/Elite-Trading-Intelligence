import test from "node:test";
import assert from "node:assert/strict";
import { cycleEvents, ledgerEvents, recordEvents } from "./trade-desk/feed.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";

const at = "2026-12-24T23:14:00.000Z";
test("a refused order is a failure, never a submission", () => {
  assert.deepEqual(recordEvents({ outcome: "rejected", at, clientOrderId: "a", reasons: ["Risk."] }).map((e) => e.kind), ["Execution failure"]);
  assert.deepEqual(recordEvents({ outcome: "executed", mode: "live", at, clientOrderId: "b", broker: "bitget", side: "buy" }).map((e) => e.kind), ["Order submission", "Exchange acknowledgement"]);
});
test("fills become opening, partial and full closure", () => {
  const f = (fillId: string, side: string, t: number) => ({ fillId, side, at: t, positionId: "p", symbol: "BTCUSDT", orderId: fillId, qty: 1, price: 1 });
  const events = ledgerEvents({ fills: [f("1", "buy", 1), f("2", "sell", 2), f("3", "sell", 3)], closed: [{ net: 1, fills: [{ fillId: "3" }] }] });
  assert.deepEqual(events.map((e) => e.kind), ["Position opening", "Partial closure", "Full closure"]);
});
test("skipped cycles add nothing, and the script parses", () => {
  assert.equal(cycleEvents({ at, skipped: "autopilot_disabled" }).length, 0);
  new Function(COMMAND_JS);
});
