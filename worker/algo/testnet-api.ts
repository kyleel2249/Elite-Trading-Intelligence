// POST /api/omnisignal/execute: routes an Omnisignal BUY plan to a paper/testnet venue. Spot cannot short, so only BUY plans are routed.
// Two paths, and neither needs a risk gateway:
//  1. In-Worker (default, always available): the plan becomes an ordinary order for the Worker's own execution flow
//     (ETI Internal Paper, or Alpaca paper / Binance testnet when credentials exist), so every in-process safeguard applies:
//     kill switch, auth, order validation, quantity cap, duplicate protection, balance/holdings check, audit log.
//     This path does NOT place stop/take-profit orders: the plan's stop and targets are returned for the operator.
//  2. Optional Python execution engine (ETI_EXECUTION_API_URL + ETI_EXECUTION_API_TOKEN): adds per-account approved
//     instruments and capital limits, venue rules, fill verification, protective OCO orders and reconciliation.
import { authorized, handleExecution } from "../execution.ts";
import { sha256Hex } from "../safeguards.ts";
import { STRATEGIES } from "./omni-api.ts";
import type { Strategy } from "./timeframes.ts";
import { loadSignalInputs } from "./market-inputs.ts";
import { journalAnalysis } from "../journal/hooks.ts";
import { expectancyFor, expectancyOptions } from "./expectancy.ts";
import { costBpsFrom, runOmnisignal } from "./omnisignal.ts";
import { activeOptions } from "./params.ts";
import type { PaperEnv } from "./paper-api.ts";

export type TestnetEnv = PaperEnv & { ETI_EXECUTION_API_URL?: string; ETI_EXECUTION_API_TOKEN?: string };
const H = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const reply = (b: unknown, status = 200) => new Response(JSON.stringify(b), { status, headers: H });
const floor = (x: number, step = 1e-6) => Math.floor(x / step + 1e-9) * step;

/** Origin of the optional Python execution engine (ETI_EXECUTION_API_URL), or null when it is not configured. */
export function executionBase(env: { ETI_EXECUTION_API_URL?: string }): string | null {
  try { return new URL(env.ETI_EXECUTION_API_URL || "").origin; } catch { return null; }
}
/** Position size from explicit operator limits: the smaller of risk-based and notional-capped quantity. */
export function sizeFor(entry: number, stop: number, riskUsd: number, maxNotionalUsd: number): number {
  const perUnit = entry - stop;
  if (!(entry > 0) || !(perUnit > 0) || !(riskUsd > 0) || !(maxNotionalUsd > 0)) return 0;
  return floor(Math.min(riskUsd / perUnit, maxNotionalUsd / entry));
}

export async function handleTestnetExecute(req: Request, env: TestnetEnv, deps: { fetchImpl?: typeof fetch; now?: () => number } = {}): Promise<Response> {
  const url = new URL(req.url);
  if (url.pathname !== "/api/omnisignal/execute") return reply({ error: "not_found" }, 404);
  if (!(await authorized(req, env))) return reply({ error: "unauthorized" }, 401);
  if (req.method !== "POST") return reply({ error: "method_not_allowed", allowed: "POST" }, 405);
  if (env.ETI_KILL_SWITCH === "true") return reply({ error: "kill_switch_active", submitsOrder: false }, 423);
  const body: any = await req.json().catch(() => null);
  if (!body || typeof body !== "object") return reply({ error: "invalid_json_body" }, 400);
  const symbol = String(body.symbol ?? "").toUpperCase(), strategy = String(body.strategy ?? "intraday") as Strategy, accountId = String(body.accountId ?? "");
  const riskUsd = Number(body.riskUsd), maxNotionalUsd = Number(body.maxNotionalUsd);
  if (!/^[A-Z0-9]{5,20}$/.test(symbol) || !STRATEGIES.includes(strategy) || !/^[A-Za-z0-9_.-]{1,64}$/.test(accountId)) return reply({ error: "invalid_request", message: "symbol, strategy and accountId are required" }, 400);
  if (typeof body.riskUsd !== "number" || typeof body.maxNotionalUsd !== "number" || !(riskUsd > 0) || !(maxNotionalUsd > 0)) return reply({ error: "invalid_request", message: "riskUsd and maxNotionalUsd must be positive numbers (explicit operator limits)" }, 400);
  return reply({ error: "legacy_testnet_executor_retired", message: "The standalone Omnisignal testnet executor is retired. Only the six assigned Gold, GBP and EUR agents may open new autonomous positions.", submitsOrder: false }, 410);
}
