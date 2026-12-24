import { test } from "node:test";
import assert from "node:assert/strict";
import { GLANCE_JS } from "./trade-desk/glance-ui.ts";

const load = () => { const window: any = {}; new Function("window", "localStorage", GLANCE_JS)(window, { getItem: () => null }); return window.etiGlance.summarize; };

test("the glance answers the five questions without claiming more than was recorded", () => {
  const cards = load()({
    mode: "live", agents: { control: { enabled: true }, last: { at: 0, outcomes: [{ symbol: "BTCUSDT", status: "blocked", reason: "risk_limit" }] } }, team: { agents: [{ name: "A", status: "Executing" }] },
    book: { account: { equity: 100, total: 5 }, positions: [{ symbol: "BTCUSDT", side: "long", size: 2, entry: 10, pnl: 5, tpsl: { state: "none" } }], pending: { orders: [] },
      executions: [{ symbol: "BTCUSDT", status: "accepted" }, { symbol: "ETHUSDT", status: "broker_rejected" }, { symbol: "SOLUSDT", status: "unconfirmed" }] },
  });
  assert.equal(cards.length, 5);
  assert.match(cards[0].lines[2], /long 20/);
  assert.match(cards[1].lines.join(), /without full TPSL/);
  assert.match(cards[3].lines[0], /blocked · risk limit/);
  assert.equal(cards[4].head, "1 accepted · 1 rejected · 1 unconfirmed");
});

test("unread positions are shown as unknown, not zero", () => {
  const cards = load()({ mode: "live", book: { error: "positions: down", account: {} } });
  assert.match(cards[0].head, /–/);
  assert.match(cards[1].head, /^– open/);
});
