import { test } from "node:test";
import assert from "node:assert/strict";
import { audited, newestKeys, oneAtATime } from "./trade-desk/guard.ts";

const store = () => {
  const data = new Map<string, string>();
  return { data, put: async (k: string, v: string) => { data.set(k, v); } };
};
const answer = (status: number, body: unknown = {}) => async () => new Response(JSON.stringify(body), { status });
const outcomeOf = async (status: number, body: unknown, pending: "unknown" | "sending", extra = {}) => {
  const kv = store();
  await audited({ ETI_EXECUTION_LOG: kv }, { clientOrderId: "a", ...extra }, answer(status, body), pending);
  return JSON.parse([...kv.data.values()][0]!).outcome;
};

test("newestKeys keeps the newest names across pages", async () => {
  const pages: any = { "": { keys: [{ name: "r:1" }, { name: "r:2" }], list_complete: false, cursor: "b" }, b: { keys: [{ name: "r:3" }], list_complete: true } };
  assert.deepEqual(await newestKeys({ list: async (o: any) => pages[o.cursor ?? ""] }, "r:", 2), ["r:2", "r:3"]);
});

test("audit outcomes match what the exchange answered", async () => {
  assert.equal(await outcomeOf(200, {}, "unknown"), "accepted");
  assert.equal(await outcomeOf(502, { error: "broker_rejected" }, "unknown"), "broker_rejected");
  assert.equal(await outcomeOf(502, { error: "broker_outcome_unknown" }, "unknown"), "unknown");
  assert.equal(await outcomeOf(502, { error: "broker_outcome_unknown" }, "sending"), "unconfirmed");
  assert.equal(await outcomeOf(502, { error: "broker_rejected" }, "sending", { action: "cancel" }), "cancel_rejected");
});

test("a second action is refused while the first holds the lock", async () => {
  let sent = 0;
  const run = async () => { sent++; return new Response("{}"); };
  const env = (changes: number | null) => ({ ETI_PORTFOLIO_DB: { prepare: () => { if (changes === null) throw new Error("down"); const s = { bind: () => s, run: async () => ({ meta: { changes } }), first: async () => null }; return s; } } });
  assert.equal((await oneAtATime(env(0), "k", run)).status, 409);
  assert.equal(sent, 0);
  assert.equal((await oneAtATime(env(null), "k", run)).status, 200);
  assert.equal((await oneAtATime(env(1), "k", run)).status, 200);
  assert.equal(sent, 2);
});
