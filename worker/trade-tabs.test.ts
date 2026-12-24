import test from "node:test";
import assert from "node:assert/strict";
import entry from "./entry.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";
import { orderHistory, reconciliationRecords } from "./trade-desk/orders.ts";
import { MemoryKV } from "./algo/kv.ts";

const token = "t".repeat(40);
const record = (r: object) => JSON.stringify({ mode: "live", broker: "bitget", symbol: "BTCUSDT", side: "buy", at: "2026-12-24T05:00:00.000Z", ...r });

test("the Trade page has four tabs and keeps every panel in one of them", () => {
  new Function(COMMAND_JS);
  assert.match(COMMAND_JS, /TABS=\["Positions","Orders","Bots","Logs"\]/);
  for (const panel of ["overview", "monitor", "held", "orderbook", "ticket", "agents", "controls", "picker", "logview"]) assert.match(COMMAND_JS, new RegExp('\\["(Positions|Orders|Bots|Logs)","' + panel + '"'));
  for (const view of ["activity()", "history()", "status()", "reconciliation()", "cycleView()", "orderLog()"]) assert.ok(COMMAND_JS.includes(view), view);
});

test("finished orders come from the exchange and refusals from the system's records", async () => {
  const kv = new MemoryKV(), real = globalThis.fetch;
  await kv.put("reject:2026-12-24T05:00:00.000Z:a", record({ outcome: "rejected", clientOrderId: "no-send", reasons: ["Risk limit."] }));
  await kv.put("exec:live:rec:2026-12-24T05:01:00.000Z:b", record({ outcome: "executed", clientOrderId: "was-unknown", reconciledAt: "2026-12-24T05:02:00.000Z", resolution: "found on the exchange" }));
  globalThis.fetch = (async (input: any) => {
    const u = String(input.url ?? input);
    if (u.includes("orders-history") && u.includes("USDT-FUTURES")) return new Response(JSON.stringify({ code: "00000", data: { entrustedList: [
      { orderId: "1", clientOid: "x", symbol: "BTCUSDT", size: "1", baseVolume: "1", priceAvg: "100", status: "filled", side: "buy", orderType: "market", uTime: "2000" },
      { orderId: "2", clientOid: "y", symbol: "ETHUSDT", size: "1", baseVolume: "0", price: "5", status: "canceled", side: "sell", orderType: "limit", uTime: "1000" },
      { orderId: "3", clientOid: "z", symbol: "ETHUSDT", size: "1", status: "live" }] } }));
    return new Response(JSON.stringify({ code: "00000", data: [] }));
  }) as typeof fetch;
  try {
    const env = { ETI_EXECUTION_LOG: kv, BITGET_API_KEY: "k", BITGET_API_SECRET: "s", BITGET_SECRET_KEY: "s", BITGET_API_PASSPHRASE: "p", BITGET_PASSPHRASE: "p" };
    const { orders } = await orderHistory(env, "live");
    assert.deepEqual(orders.map((o) => [o.clientOrderId, o.status]), [["no-send", "Rejected"], ["x", "Filled"], ["y", "Cancelled"]]);
    assert.equal(orders[0].reason, "Risk limit.");
    assert.equal((await orderHistory(env, "demo")).orders.length, 0);
    const { records } = await reconciliationRecords(env, "live");
    assert.deepEqual(records.map((r) => [r.clientOrderId, r.state]), [["was-unknown", "Reconciled"]]);
  } finally { globalThis.fetch = real; }
});

test("anonymous callers cannot read live order history or reconciliation records", async () => {
  const env = { ETI_EXECUTION_LOG: new MemoryKV(), ETI_EXECUTION_TOKEN: token, ETI_OPEN_TRADING: "false" };
  for (const view of ["orders", "reconciliation"]) assert.equal((await entry.fetch(new Request("https://x.test/api/command?view=" + view + "&mode=live"), env)).status, 401);
});
