import test from "node:test";
import assert from "node:assert/strict";
import { handlePaper, runPaperCycle, type PaperEnv } from "./algo/paper-api.ts";
import main from "./main.ts";

const TOKEN = "t".repeat(40);
const store = () => {
  const m = new Map<string, string>();
  return { m, get: async (k: string) => m.get(k) ?? null, put: async (k: string, v: string) => { m.set(k, v); }, list: async (o: { prefix: string; limit?: number }) => ({ keys: [...m.keys()].filter(k => k.startsWith(o.prefix)).sort().slice(0, o.limit ?? 1000).map(name => ({ name })) }) };
};
const env = (kv = store(), extra: Partial<PaperEnv> = {}) => ({ ETI_EXECUTION_TOKEN: TOKEN, ETI_EXECUTION_LOG: kv as any, ETI_PAPER_SYMBOLS: "XAUUSDT,GBPUSDUSDT,EURUSDUSDT", ETI_PAPER_AUTOEXECUTE: "true", ...extra }) as PaperEnv & { kv: ReturnType<typeof store> };

test("legacy generic paper cycle is a no-op regardless of old symbol or autoexecute settings", async () => {
  let calls = 0;
  const kv = store(), e = env(kv, { ETI_PAPER_SYMBOLS: "BTCUSDT,ETHUSDT", ETI_PAPER_AUTOEXECUTE: "true" });
  const result = await runPaperCycle(e, { now: () => 1_860_000, fetchImpl: (async () => { calls++; throw new Error("must not fetch"); }) as any });
  assert.equal(result.ran, false);
  assert.equal(result.reason, "legacy_generic_paper_cycle_retired");
  assert.deepEqual(result.items, []);
  assert.equal(calls, 0);
  assert.equal(kv.m.size, 0);
});

test("scheduled Worker no longer dispatches the generic paper cycle or writes its heartbeat", async () => {
  const kv = store(), e = env(kv) as any, waited: Promise<unknown>[] = [];
  await (main as any).scheduled({ cron: "* * * * *" }, e, { waitUntil: (p: Promise<unknown>) => { waited.push(p); } });
  await Promise.allSettled(waited);
  assert.equal(kv.m.has("eti:paper:lastrun"), false);
  assert.equal(kv.m.has("eti:paper:state"), false);
});

test("manual legacy paper position-management endpoints remain authenticated", async () => {
  const e = env();
  const status = await handlePaper(new Request("https://e.test/api/paper/status", { headers: { authorization: "Bearer " + TOKEN } }), e);
  assert.equal(status.status, 200);
  const unauth = await handlePaper(new Request("https://e.test/api/paper/status"), e);
  assert.equal(unauth.status, 401);
});
