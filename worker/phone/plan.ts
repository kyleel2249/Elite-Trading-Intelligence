/**
 * POST /api/agents/phone-plan — the assigned agents' decisions for a phone that trades on Bitget itself.
 * Stateless: it writes nothing durable and can never place an order. When market data is missing it answers with
 * the Bitget paths to fetch, and the phone calls again with the responses.
 */
import { runAgentAutopilotCycle } from "../agents/autopilot.ts";
import { normalizeBitgetAgentAccount } from "../agents/route.ts";
import { TRADING_SYMBOLS } from "../agents/portfolio-config.ts";
import { rateLimited } from "../analysis/api.ts";
import { FEED_PATH, phoneFeed, type PhoneFeed } from "./feed.ts";

const MAX_BODY = 3_000_000, MAX_RESPONSES = 80;
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });

/** Lives for one request, so a plan never touches the shared audit log, schedule claims or reports. */
function memoryKv() {
  const rows = new Map<string, string>();
  return {
    async get(k: string) { return rows.get(k) ?? null; },
    async put(k: string, v: string) { rows.set(k, v); },
    async delete(k: string) { rows.delete(k); },
    async list(o: { prefix?: string } = {}) { return { keys: [...rows.keys()].filter((k) => k.startsWith(o.prefix ?? "")).sort().map((name) => ({ name })), list_complete: true }; },
  };
}

function lastPriceOf(feed: PhoneFeed, symbol: string): number {
  for (const [path, body] of Object.entries(feed.responses)) {
    if (!/\/tickers?\?/.test(path) || !path.includes("symbol=" + symbol)) continue;
    try {
      const data = JSON.parse(body).data, row = Array.isArray(data) ? data[0] : data;
      const price = Number(row?.lastPr ?? row?.lastPrice);
      if (price > 0) return price;
    } catch { /* unreadable response: try the next one */ }
  }
  return 0;
}

type Run = (request: Request, env: any) => Promise<Response> | Response;

export async function phonePlan(request: Request, env: any, rawEnv: any, app: Run, now = Date.now()): Promise<Response> {
  if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405);
  if (env.ETI_KILL_SWITCH === "true") return json({ error: "execution_disabled" }, 423);
  const wait = rateLimited("phone:" + (request.headers.get("cf-connecting-ip") ?? "unknown"), 1, now, 60);
  if (wait !== null) return json({ error: "rate_limited", message: "Too many plan requests; retry in " + wait + " s." }, 429);
  const text = await request.text();
  if (text.length > MAX_BODY) return json({ error: "body_too_large" }, 413);
  let body: any;
  try { body = JSON.parse(text); } catch { return json({ error: "invalid_json" }, 400); }
  const style = body?.style;
  if (style !== "scalping" && style !== "day_trading") return json({ error: "invalid_style" }, 400);
  const supplied = Object.entries(body.responses ?? {});
  if (supplied.length > MAX_RESPONSES || supplied.some(([k, v]) => !FEED_PATH.test(k) || typeof v !== "string")) return json({ error: "invalid_market_data" }, 400);
  const assets = Array.isArray(body.assets) ? body.assets : null, positions = Array.isArray(body.positions) ? body.positions : null, orders = Array.isArray(body.orders) ? body.orders : null;
  if (!assets || !positions || !orders) return json({ error: "account_state_required", message: "Send the USDT futures assets, positions and pending orders read from Bitget." }, 400);

  const feed: PhoneFeed = { responses: Object.fromEntries(supplied) as Record<string, string>, missing: new Set() };
  const kv = memoryKv();
  const scoped = { ...rawEnv, ETI_EXECUTION_LOG: kv, ETI_AGENT_DB: undefined, ETI_PORTFOLIO_DB: undefined, ETI_MARKET_DB: undefined, ETI_AGENT_AUTOPILOT_ENABLED: "true", ETI_AGENT_AUTOPILOT_EXECUTION_MODE: "bitget_live" };
  const summary: any = await phoneFeed.run(feed, () => runAgentAutopilotCycle(
    { ...env, ...scoped },
    { fetch: (r: Request) => app(r, scoped) },
    now, style,
    {
      loadBitgetState: async () => ({ positions, orders }),
      phone: { accountFor: (symbol) => {
        const price = lastPriceOf(feed, symbol);
        return price > 0 ? (normalizeBitgetAgentAccount("usdt-futures", symbol, assets, positions, price) as Record<string, number> | null) ?? undefined : undefined;
      } },
    },
  ));
  const needs = [...feed.missing].filter((k) => !(k in feed.responses)).slice(0, MAX_RESPONSES);
  if (needs.length) return json({ ok: true, complete: false, needs });
  const outcomes: any[] = summary.outcomes ?? [];
  return json({
    ok: true, complete: true, style, symbols: TRADING_SYMBOLS, skipped: summary.skipped ?? null,
    intents: outcomes.filter((o) => o.status === "phone_intent").map((o) => o.intent),
    outcomes: outcomes.map((o) => ({ symbol: o.symbol, status: o.status, reason: o.reason ?? o.error ?? "" })),
  });
}
