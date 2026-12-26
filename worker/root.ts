/** Outermost Worker layer: routes signed Bitget traffic through the gateway and reports whether the connection works. */
import entry from "./entry.ts";
import { spotCandles } from "./analysis/spot.ts";
import { verifyBitgetConnectivity, bitgetCreds } from "./bitget/api.ts";
import { installBitgetEgress } from "./bitget/private-egress.ts";
import { withDefaultVars } from "./config/defaults.ts";
import { DEMO_HTML, DEMO_CSP } from "./demo-page.ts";

export interface Connection { ok: boolean; checkedAt: number; checks: { name: string; ok: boolean; error: string | null }[]; problem: string | null }

const TTL_MS = 60_000;
let cached: Connection | null = null;
export const _resetConnection = () => { cached = null; };

/** Read-only and free of balances. Cached so public callers cannot spend the Bitget rate limit. */
export async function bitgetConnection(env: any, now = Date.now()): Promise<Connection> {
  if (cached && now - cached.checkedAt < TTL_MS) return cached;
  const creds = bitgetCreds(env);
  if (!creds.complete) return { ok: false, checkedAt: now, checks: [], problem: "Bitget secrets missing: " + creds.missing.join(", ") };
  const result = await verifyBitgetConnectivity(env);
  // Trading uses USDT futures, so a key without spot permission still counts as connected.
  const futures = result.checks.filter((c) => c.name.startsWith("usdt_futures"));
  const failed = futures.find((c) => !c.ok);
  cached = {
    ok: !failed, checkedAt: now,
    checks: result.checks.map((c) => ({ name: c.name, ok: c.ok, error: c.error })),
    problem: failed ? "Bitget connection failed: " + failed.error : null,
  };
  return cached;
}

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });

export default {
  async fetch(request: Request, env: any): Promise<Response> {
    installBitgetEgress(env);
    const path = new URL(request.url).pathname;
    if ((path === "/demo" || path === "/demo/") && request.method === "GET")
      return new Response(DEMO_HTML, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "content-security-policy": DEMO_CSP, "x-content-type-options": "nosniff", "referrer-policy": "no-referrer" } });
    if (path === "/api/bitget/connection") {
      if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405);
      return json(await bitgetConnection(withDefaultVars(env)));
    }
    // Read-only market data for the Oracle and Meridian analysts.
    if (path === "/api/analysts/spot" && request.method === "GET") {
      try { return Response.json(await spotCandles(env.TWELVEDATA_API_KEY), { headers: { "cache-control": "no-store" } }); }
      catch (error) { return Response.json({ error: (error as Error).message }, { status: 503 }); }
    }
    const response = await entry.fetch(request, env);
    // The trade page and the phone both list liveBlockers, so a broken connection shows on each.
    if (path !== "/api/autotrade" || request.method !== "GET" || !response.ok) return response;
    const connection = await bitgetConnection(withDefaultVars(env));
    const body: any = await response.json();
    if (connection.problem) body.liveBlockers = [...(body.liveBlockers ?? []), connection.problem];
    return json({ ...body, bitget: connection }, response.status);
  },
  async scheduled(event: { cron?: string }, env: any, ctx: { waitUntil(p: Promise<unknown>): void }) {
    installBitgetEgress(env);
    return entry.scheduled(event, env, ctx);
  },
};
