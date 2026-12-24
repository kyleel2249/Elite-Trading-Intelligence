import test from "node:test";
import assert from "node:assert/strict";
import { paperTrades, tradeHistory } from "./trade-desk/history.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";

test("losing paper trades are kept with agent and reason", () => {
  const [t] = paperTrades({ orders: { o1: { clientOrderId: "c" }, o2: { reason: "stop_loss" } }, closed: [{ id: "T1", symbol: "BTCUSDT", net: -5, gross: -4, fees: 1, unknownFees: 0, entryAt: 1, exitAt: 2, fills: [{ orderId: "o1" }, { orderId: "o2" }] }] },
    [{ clientOrderId: "c", executionSource: { strategyId: "scalping" } }]);
  assert.deepEqual([t.net, t.agent, t.reason], [-5, "Scalping bot", "stop loss"]);
});
test("an empty system has an empty history, and the script parses", async () => {
  assert.deepEqual((await tradeHistory({}, "live")).trades, []);
  new Function(COMMAND_JS);
});
