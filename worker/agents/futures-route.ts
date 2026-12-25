/**
 * Legacy Binance USD-M testnet maintenance routes.
 * The separate Futures agent and its dashboard/analyze/execute endpoints are retired.
 * The remaining gateway is close-only for existing positions; new portfolio entries use the six Bitget agents.
 */
import { authenticate, isOperator } from "../auth/session.ts";
import { handleFutures } from "../futures.ts";
import type { FuturesEnv } from "../futures.ts";
import { runFuturesMonitor } from "../futures-monitor.ts";
import type { SymbolFilters } from "./filters.ts";
import type { AgentsEnv } from "./route.ts";

export type FuturesAgentsEnv = AgentsEnv & FuturesEnv;
interface App<E> { fetch(request: Request, env: E): Promise<Response> | Response }

const HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: HEADERS });

async function bearerOk(req: Request, env: FuturesEnv): Promise<boolean> {
  if ((env as any).ETI_OPEN_TRADING === "true") return true;
  const token = env.ETI_EXECUTION_TOKEN, supplied = req.headers.get("authorization")?.replace(/^Bearer\s+/i, "");
  if (!token || !supplied || supplied.length !== token.length) return false;
  const [a, b] = await Promise.all([token, supplied].map((v) => crypto.subtle.digest("SHA-256", new TextEncoder().encode(v))));
  const x = new Uint8Array(a), y = new Uint8Array(b); let difference = 0;
  for (let i = 0; i < x.length; i++) difference |= x[i] ^ y[i];
  return difference === 0;
}

/** Read-only parser retained for diagnostics of historical Binance testnet contracts. */
export function parseFuturesFilters(info: any, symbol: string): SymbolFilters | null {
  const item = Array.isArray(info?.symbols) ? info.symbols.find((x: any) => x.symbol === symbol) : null;
  if (!item || !Array.isArray(item.filters)) return null;
  const filters: SymbolFilters = {};
  for (const filter of item.filters) {
    if (filter.filterType === "LOT_SIZE") { filters.stepSize = Number(filter.stepSize); filters.minQty = Number(filter.minQty); filters.maxQty = Number(filter.maxQty); }
    else if (filter.filterType === "PRICE_FILTER") { filters.tickSize = Number(filter.tickSize); filters.minPrice = Number(filter.minPrice); filters.maxPrice = Number(filter.maxPrice); }
    else if (filter.filterType === "MIN_NOTIONAL") filters.minNotional = Number(filter.notional ?? filter.minNotional);
  }
  return filters.stepSize || filters.tickSize || filters.minNotional ? filters : null;
}

export function withFutures<E extends FuturesAgentsEnv>(base: App<E>): App<E> {
  return {
    async fetch(request, env) {
      const path = new URL(request.url).pathname;
      if (path === "/agents/futures" || path === "/agents/futures/" || path === "/api/agents/futures/analyze" || path === "/api/agents/futures/execute") {
        return reply({ error: "legacy_futures_agent_retired", message: "The separate Binance testnet futures agent is retired. Only the six Gold, GBP and EUR portfolio agents may open positions." }, 410);
      }
      if (path === "/api/futures/monitor" || path === "/api/futures/monitor/run") {
        const run = path.endsWith("/run");
        if (request.method !== (run ? "POST" : "GET")) return reply({ error: "method_not_allowed" }, 405);
        if (!(await bearerOk(request, env))) return reply({ error: "unauthorized" }, 401);
        if (run) return reply(await runFuturesMonitor(env, Date.now()));
        const last = env.ETI_EXECUTION_LOG ? await env.ETI_EXECUTION_LOG.get("futures:monitor") : null;
        return last ? reply(JSON.parse(last)) : reply({ error: "monitor_has_not_run" }, 404);
      }
      if (path.startsWith("/api/futures")) return handleFutures(request, env);
      return base.fetch(request, env);
    },
  };
}
