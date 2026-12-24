import test from "node:test";
import assert from "node:assert/strict";
import { orderState, pendingOrders } from "./trade-desk/pending.ts";
import { lookupOrder, unresolvedUnknown } from "./trade-desk/unknown.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";

const at = new Date(Date.now() - 120_000).toISOString();
function kvWith() {
  const m = new Map([["exec:live:rec:" + at + ":abc12345", JSON.stringify({ outcome: "unknown", broker: "oanda", mode: "live", symbol: "EUR_USD", side: "buy", quantity: 5, clientOrderId: "abc12345", at })]]);
  return { get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, list: async ({ prefix }: { prefix: string }) => ({ keys: [...m.keys()].filter((k) => k.startsWith(prefix)).map((name) => ({ name })) }) };
}
const env = () => ({ ETI_EXECUTION_LOG: kvWith(), OANDA_API_TOKEN: "t", OANDA_ACCOUNT_ID: "1" });
const answer = (status: number, body: unknown) => (async () => new Response(JSON.stringify(body), { status })) as unknown as typeof fetch;

test("exchange statuses map to the seven labels", () => {
  assert.deepEqual(["live", "partially_filled", "filled", "canceled", "rejected", "expired", "unknown"].map((s) => orderState(s, 0)), ["Pending", "Partially filled", "Filled", "Cancelled", "Rejected", "Expired", "Execution unknown"]);
});
test("an unknown order is listed and blocks its venue only", async () => {
  const e = env();
  assert.ok(await unresolvedUnknown(e.ETI_EXECUTION_LOG, "oanda"));
  assert.equal(await unresolvedUnknown(e.ETI_EXECUTION_LOG, "bitget"), null);
  const listed = await pendingOrders({ ETI_EXECUTION_LOG: e.ETI_EXECUTION_LOG }, "live");
  assert.equal(listed.orders[0].status, "Execution unknown");
});
test("reconciliation clears only on a definite answer", async () => {
  const e = env();
  assert.equal((await lookupOrder(e, "abc12345", { fetchImpl: answer(500, {}) })).resolved, false);
  assert.ok(await unresolvedUnknown(e.ETI_EXECUTION_LOG, "oanda"));
  assert.equal((await lookupOrder(e, "abc12345", { fetchImpl: answer(404, {}) })).resolved, true);
  assert.equal(await unresolvedUnknown(e.ETI_EXECUTION_LOG, "oanda"), null);
});
test("the served script still parses", () => { new Function(COMMAND_JS); });
