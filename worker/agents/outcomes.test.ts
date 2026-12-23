import assert from "node:assert/strict";
import test from "node:test";
import { persistAgentOutcome } from "./persistence.ts";

function db() {
  const events = new Map<string, unknown[]>();
  return {
    events,
    prepare(sql: string) {
      assert.match(sql, /INSERT OR IGNORE INTO eti_agent_outcomes/);
      return { bind(...values: unknown[]) { return { async run() {
        const id = String(values[0]);
        if (events.has(id)) return { meta: { changes: 0 } };
        events.set(id, values);
        return { meta: { changes: 1 } };
      }, async all() { return { results: [] }; } }; } };
    },
  };
}
const event = {
  eventId: "fill-event-0001", decisionId: "decision-0001",
  occurredAt: "2026-12-23T10:00:00.000Z", symbol: "BTCUSDT",
  venue: "bitget" as const, status: "partially_filled" as const,
  orderId: "bitget-order-1", quantity: 0.01, averageFillPrice: 90000,
  fees: 0.12, funding: -0.03, slippageBps: 1.8,
  metadata: { fillCount: 2 },
};

test("agent outcome lifecycle events persist idempotently with execution economics", async () => {
  const store = db();
  assert.deepEqual(await persistAgentOutcome(store as any, event, Date.parse("2026-12-23T10:01:00.000Z")), { status: "stored", id: event.eventId });
  assert.deepEqual(await persistAgentOutcome(store as any, event, Date.parse("2026-12-23T10:01:00.000Z")), { status: "duplicate", id: event.eventId });
  const values = store.events.get(event.eventId)!;
  assert.equal(values[1], event.decisionId);
  assert.equal(values[5], "bitget");
  assert.equal(values[6], "partially_filled");
  assert.equal(values[12], -0.03);
});

test("agent outcome validation rejects invalid identity, future timestamps and unsafe measures", async () => {
  const store = db();
  const now = Date.parse("2026-12-23T10:01:00.000Z");
  await assert.rejects(() => persistAgentOutcome(store as any, { ...event, eventId: "x" }, now), /invalid_outcome_identity/);
  await assert.rejects(() => persistAgentOutcome(store as any, { ...event, occurredAt: "2026-12-24T00:00:00.000Z" }, now), /invalid_outcome_identity/);
  await assert.rejects(() => persistAgentOutcome(store as any, { ...event, quantity: -1 }, now), /negative_execution_measure/);
  await assert.rejects(() => persistAgentOutcome(store as any, { ...event, netPnl: Number.NaN }, now), /invalid_net_pnl/);
  await assert.rejects(() => persistAgentOutcome(store as any, { ...event, status: "mystery" }, now), /invalid_outcome_market_or_status/);
});
