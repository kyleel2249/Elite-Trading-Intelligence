/** Safeguards for manual risk-reducing actions: complete KV reads, one action at a time, and an audit record for each. */
import { withExecutionLock } from "../execution-lock.ts";

/** KV lists oldest first, so every page is walked to keep the newest names. */
export async function newestKeys(kv: any, prefix: string, count: number): Promise<string[]> {
  let names: string[] = [], cursor: string | undefined;
  for (let i = 0; i < 100; i++) {
    const page: any = await kv.list({ prefix, limit: 1000, ...(cursor ? { cursor } : {}) });
    names = names.concat(page.keys.map((k: any) => k.name)).sort().slice(-count);
    if (page.list_complete !== false || !page.cursor) break;
    cursor = page.cursor;
  }
  return names;
}

export const actionId = (kind: string) => "eti-" + kind + "-" + crypto.randomUUID().replace(/-/g, "").slice(0, 16);

/** Records the intent before sending and the venue's answer after it. `pending` is "unknown" only when the order can be looked up by client id. */
export async function audited(env: any, record: Record<string, any>, send: () => Promise<Response>, pending: "unknown" | "sending" = "sending"): Promise<Response> {
  const at = new Date().toISOString(), key = "exec:live:rec:" + at + ":" + record.clientOrderId;
  const save = async (extra: Record<string, unknown>) => {
    const put = async () => env.ETI_EXECUTION_LOG?.put(key, JSON.stringify({ mode: "live", at, ...record, ...extra }), { expirationTtl: 90 * 86400 });
    try { await put(); }
    catch {
      // KV allows one write per key per second.
      await new Promise((r) => setTimeout(r, 1100));
      await put().catch((e) => console.error("audit", record.clientOrderId, e instanceof Error ? e.message : e));
    }
  };
  await save({ outcome: pending });
  const res = await send();
  const body: any = res.ok ? {} : await res.clone().json().catch(() => ({}));
  const outcome = res.ok ? "accepted"
    : body.error === "broker_outcome_unknown" ? (pending === "unknown" ? "unknown" : "unconfirmed")
    : record.action === "cancel" ? "cancel_rejected" : "broker_rejected";
  await save({ outcome, ...(res.ok ? {} : { reasons: [body.message ?? "HTTP " + res.status] }) });
  return res;
}

/** Refuses a second identical action while the first is still waiting for the exchange. */
export async function oneAtATime(env: any, key: string, fn: () => Promise<Response>): Promise<Response> {
  const db = env.ETI_PORTFOLIO_DB;
  if (!db?.prepare) return fn();
  const run = await withExecutionLock(db, key, 60_000, fn);
  if (run.ran) return run.value;
  // These actions only reduce risk, so an unreachable lock store does not block them.
  if (run.reason !== "locked") return fn();
  return new Response(JSON.stringify({ error: "already_in_progress", message: "The same action is still waiting for the exchange. Nothing new was sent." }), { status: 409, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" } });
}
