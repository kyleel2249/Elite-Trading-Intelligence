import test from "node:test";
import assert from "node:assert/strict";
import { belongs, listSessions, sessionReport, sessionsTick, syncSession } from "./trade-desk/sessions.ts";
import { tradeReport } from "./trade-desk/command.ts";

function memory() {
  const m = new Map<string, string>();
  return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => void m.set(k, v),
    list: async ({ prefix }: { prefix: string }) => ({ keys: [...m.keys()].filter((k) => k.startsWith(prefix)).sort().map((name) => ({ name })), list_complete: true }) };
}
const t0 = Date.parse("2026-12-24T09:00:00Z"), min = 60_000;
const control = (mode: "demo" | "live", enabled = true) => ({ enabled, mode, symbols: ["BTCUSDT"], styles: ["scalping" as const], leverage: 1, marginMode: "isolated" as const, updatedAt: "" });
const record = (kv: any, mode: string, at: number, id: string) => kv.put(`exec:${mode === "live" ? "live" : "paper"}:rec:${new Date(at).toISOString()}:${id}`,
  JSON.stringify({ mode, at: new Date(at).toISOString(), clientOrderId: id, symbol: "BTCUSDT", side: "buy", quantity: 1, broker: "bitget", outcome: "accepted" }));

test("start, mode switch, midnight and stop each bound a session", async () => {
  const kv = memory();
  await syncSession(kv, control("demo"), t0);
  await syncSession(kv, control("demo"), t0 + min);
  await syncSession(kv, control("live"), t0 + 2 * min);
  await syncSession(kv, control("live"), t0 + 16 * 60 * min);
  await syncSession(kv, control("live", false), t0 + 17 * 60 * min);
  const rows = (mode: string) => [...kv.m].filter(([k]) => k.startsWith(`session:${mode}:`)).map(([, v]) => JSON.parse(v));
  assert.equal(rows("demo").length, 1);
  assert.equal(rows("demo")[0].to, t0 + 2 * min);
  assert.deepEqual(rows("live").map((s) => s.to), [Date.parse("2026-12-25T00:00:00Z"), t0 + 17 * 60 * min]);
});

test("a finished session is saved with its logs, kept apart by mode, and downloadable as PDF", async () => {
  const kv = memory(), env: any = { ETI_EXECUTION_LOG: kv, ETI_EXECUTION_TOKEN: "x".repeat(32) };
  await kv.put("autotrade:control", JSON.stringify(control("demo")));
  await sessionsTick(env, t0);
  await record(kv, "paper", t0 + min, "demo-order");
  await record(kv, "live", t0 + min, "live-order");
  await record(kv, "paper", t0 - 60 * min, "earlier-order");
  await kv.put("autotrade:control", JSON.stringify(control("demo", false)));
  await sessionsTick(env, t0 + 2 * min);
  await sessionsTick(env, t0 + 10 * min);
  const id = "run-" + new Date(t0).toISOString(), saved = kv.m.get("session-report:demo:" + id)!;
  assert.match(saved, /Performance summary[\s\S]*Rejected and blocked[\s\S]*reconciliation[\s\S]*demo-order[\s\S]*Activity log[\s\S]*Alerts/);
  assert.doesNotMatch(saved, /live-order|earlier-order/);
  assert.equal(await sessionReport(env, "demo", id), saved);
  const sessions = await listSessions(env, "demo", t0 + 10 * min);
  assert.deepEqual(sessions.map((s) => s.id), [id, "day-2026-12-24"]);
  assert.match((await sessionReport(env, "demo", "day-2026-12-24", t0 + 10 * min))!, /earlier-order/);
  assert.ok(belongs(sessions[0], [], t0 + min));

  const get = (q: string) => tradeReport(new Request("https://x/api/trade-desk/report?" + q, { headers: { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN } }), env);
  const pdf = await get("mode=demo&type=session&ref=" + encodeURIComponent(id));
  assert.equal(pdf.status, 200);
  assert.equal((await pdf.text()).slice(0, 8), "%PDF-1.4");
  assert.equal((await get("mode=demo&type=session&ref=bad")).status, 404);
});
