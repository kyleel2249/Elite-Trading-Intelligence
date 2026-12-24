/** Persisted Trade page execution policy. Agent cycles read this exact record before analysis. */
import { CONTROL_KEY, liveBlockers, parseControl, readControl } from "./control.ts";
import { runAgentAutopilotCycle } from "../agents/autopilot.ts";

const headers = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" };
const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers });
const readJson = async (kv: any, key: string) => {
  try { return JSON.parse((await kv?.get(key)) || "null"); } catch { return null; }
};

type App = { fetch(request: Request, env: any): Promise<Response> | Response };
export function withAutoTradeControl(base: App): App {
  return { async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname !== "/api/autotrade") return base.fetch(request, env);
    if (request.method === "GET") {
      const [control, last, heartbeat] = await Promise.all([
        readControl(env.ETI_EXECUTION_LOG),
        readJson(env.ETI_EXECUTION_LOG, "agent-autopilot:last"),
        readJson(env.ETI_EXECUTION_LOG, "agent-autopilot:heartbeat"),
      ]);
      return reply({
        enabled: control ? control.enabled : env.ETI_AGENT_AUTOPILOT_ENABLED === "true",
        mode: control?.mode ?? (env.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live" ? "live" : "demo"),
        control, last, heartbeat, liveBlockers: liveBlockers(env),
      });
    }
    if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
    if (!env.ETI_EXECUTION_LOG?.get || !env.ETI_EXECUTION_LOG?.put) return reply({ error: "agent_control_storage_unavailable" }, 503);
    const body: any = await request.json().catch(() => null);
    const action = String(body?.action ?? "");
    if (!["start", "stop", "sync", "run"].includes(action)) return reply({ error: "invalid_action" }, 400);
    const previous = await readControl(env.ETI_EXECUTION_LOG).catch(() => null);
    if (action === "stop") {
      const stopped = previous ? { ...previous, enabled: false, updatedAt: new Date().toISOString() } : { enabled: false, mode: "demo", symbols: ["BTCUSDT", "ETHUSDT", "SOLUSDT"], styles: ["day_trading"], setupFamilies: ["liquidity_sweep_fvg", "breakout_retest"], strategies: ["intraday"], leverage: 1, marginMode: "isolated", updatedAt: new Date().toISOString() };
      await env.ETI_EXECUTION_LOG.put(CONTROL_KEY, JSON.stringify(stopped), { expirationTtl: 60 * 60 * 24 * 90 });
      return reply({ ok: true, message: "Auto-trade stopped. Open positions and resting orders are unchanged." });
    }
    const mode = action === "sync" ? (previous?.mode ?? "demo") : (body?.mode === "live" ? "live" : "demo");
    const enabled = action === "start" || action === "run" ? true : (previous?.enabled ?? env.ETI_AGENT_AUTOPILOT_ENABLED === "true");
    const candidate = {
      enabled, mode,
      symbols: body?.symbols ?? previous?.symbols ?? [],
      styles: body?.styles ?? previous?.styles ?? [],
      setupFamilies: body?.setupFamilies ?? previous?.setupFamilies ?? ["liquidity_sweep_fvg", "breakout_retest"],
      strategies: body?.strategies ?? previous?.strategies ?? ["scalp", "intraday"],
      leverage: body?.leverage ?? previous?.leverage ?? 1,
      marginMode: body?.marginMode ?? previous?.marginMode ?? "isolated",
      updatedAt: new Date().toISOString(),
    };
    const control = parseControl(candidate);
    if (!control) return reply({ error: "invalid_agent_selection", message: "Select at least one symbol. Empty styles, setups or strategies deliberately disable new agent entries." }, 400);
    if (action !== "sync" && mode === "live") {
      if (body?.confirm !== "LIVE") return reply({ error: "live_confirmation_required", message: "Type LIVE to authorize real-money agent execution." }, 403);
      const blockers = liveBlockers(env);
      if (blockers.length) return reply({ error: "live_execution_blocked", message: blockers.join("; "), liveBlockers: blockers }, 409);
    }
    await env.ETI_EXECUTION_LOG.put(CONTROL_KEY, JSON.stringify(control), { expirationTtl: 60 * 60 * 24 * 90 });
    if (action !== "run") return reply({ ok: true, message: action === "start" ? "Auto-trade enabled with the selected pairs, styles, setups and strategies." : "Agent execution selections synchronized." });
    const results: any[] = [];
    try {
      for (const style of control.styles) {
        results.push(await runAgentAutopilotCycle(env, base, Date.now(), style));
      }
      return reply({ ok: true, results, message: "Selected agent cycles completed." });
    } finally {
      const restore = previous ?? { ...control, enabled: false };
      await env.ETI_EXECUTION_LOG.put(CONTROL_KEY, JSON.stringify(restore), { expirationTtl: 60 * 60 * 24 * 90 });
    }
  }};
}
