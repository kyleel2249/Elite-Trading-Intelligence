import test from "node:test";
import assert from "node:assert/strict";
import { diff, pushHost } from "./trade-desk/notifications.ts";
import { NOTIFY_JS } from "./trade-desk/notifications-ui.ts";
const p = { key: "k", symbol: "BTCUSDT", side: "long", size: 1, entry: 100, mark: 100, pnl: 0, agent: "Atlas", stop: 90, target: 120, tpsl: { state: "active", summary: "TPSL active" } };

test("first observation is a baseline, then open, P&L, TPSL and close are reported", () => {
  const a = diff(null, { positions: [] }, [], [], 1);
  assert.equal(a.notes.length, 0);
  const b = diff(a.next, { positions: [p] }, [], [], 2);
  assert.match(b.notes[0].body, /Atlas.*BTCUSDT BUY.*at 100/);
  const c = diff(b.next, { positions: [{ ...p, pnl: 5, stop: 95 }] }, [], [], 3);
  assert.equal(c.notes.length, 2);
  const d = diff(c.next, { positions: [], closed: [{ symbol: "BTCUSDT", at: 4, pnl: 5 }] }, [], [], 4);
  assert.match(d.notes[0].body, /Realised P&L \+5\.00/);
});
test("a disconnect alerts once and never looks like a closure", () => {
  const a = diff(null, { positions: [p] }, [], [], 1), b = diff(a.next, { error: "timeout", positions: [] }, [], [], 2);
  assert.deepEqual(b.notes.map((n) => n.title), ["Exchange disconnected"]);
  assert.equal(diff(b.next, { error: "timeout" }, [], [], 3).notes.length, 0);
});
test("push endpoints are restricted and the page script parses", () => {
  assert.ok(pushHost("https://fcm.googleapis.com/fcm/send/x"));
  assert.ok(!pushHost("https://evil.example/fcm.googleapis.com"));
  new Function(NOTIFY_JS);
});
