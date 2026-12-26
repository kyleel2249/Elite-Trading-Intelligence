import { phonePlan } from "./phone/plan.ts";
import { handleDemo, marketPrice, sweepDemoPositions } from "./demo-simulator.ts";
import { agentSchedule } from "./agents/schedule.ts";
/** Worker entrypoint: wraps main.ts with the trade desk (order entry + auto-trade control) without changing existing layers. */
import main from "./main.ts";
import { runAgentAutopilotCycle } from "./agents/autopilot.ts";
import { authenticate, isOperator, rateLimit } from "./auth/session.ts";
import { AGENT_FLOOR_CSS, AGENT_FLOOR_JS } from "./agents/floor.ts";
import { bitgetLimits } from "./bitget/limits.ts";
import { withDefaultVars } from "./config/defaults.ts";
import { TRADING_SYMBOLS } from "./agents/portfolio-config.ts";
import { withD1KvCompatibility } from "./storage/d1-kv.ts";
import { INTELLIGENCE_CSS, INTELLIGENCE_HTML, INTELLIGENCE_JS } from "./trade-desk/intelligence-ui.ts";
import { REPORTS_HTML, REPORTS_JS } from "./trade-desk/reports-ui.ts";
import { NOTIFY_JS } from "./trade-desk/notifications-ui.ts";
import { enforceLiveTpsl } from "./trade-desk/tpsl-live.ts";
import { collectAlerts, commandCentre, tradeIntelligence, tradeNotifications, tradeReport } from "./trade-desk/command.ts";
import { sessionsTick, syncSession } from "./trade-desk/sessions.ts";
import { COMMAND_CSS, COMMAND_JS } from "./trade-desk/command-ui.ts";
import { blockedSymbols, marketStatus } from "./trade-desk/market-status.ts";
import { CONTROL_KEY, liveBlockers, overrides, parseControl, readControl, styleForCron } from "./trade-desk/control.ts";
import { TRADE_DESK_CSS, TRADE_DESK_JS } from "./trade-desk/ui.ts";

const reply = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", "x-content-type-options": "nosniff" } });
const asset = (body: string, type: string) => new Response(body, { headers: { "content-type": type + "; charset=utf-8", "cache-control": "public, max-age=60", "x-content-type-options": "nosniff" } });
const full = (env: any) => withD1KvCompatibility(withDefaultVars(env)) as any;

/** Saved pairs must be tradable on the exchange itself. Live changes are refused when that cannot be checked. */
async function refusePairs(control: { mode: string; symbols: string[] }): Promise<Response | null> {
  const blocked = await blockedSymbols(control.symbols);
  if (blocked?.length) return reply({ error: "instrument_unavailable", message: "Not tradable on Bitget USDT-M right now: " + blocked.join(", ") + ". Remove or replace these pairs.", symbols: blocked }, 409);
  if (!blocked && control.mode === "live") return reply({ error: "instruments_unverified", message: "Bitget's contract list cannot be read, so live pairs cannot be verified. Try again shortly." }, 503);
  return null;
}

/** Saves the switch and records the session boundary. A tracking failure never blocks a start or stop. */
async function saveControl(kv: any, control: any) {
  await kv.put(CONTROL_KEY, JSON.stringify(control));
  await syncSession(kv, control).catch((e) => console.error("session", e instanceof Error ? e.message : e));
}

async function autotrade(request: Request, env: any): Promise<Response> {
  const e = full(env), kv = e.ETI_EXECUTION_LOG;
  if (request.method === "GET") {
    const control = await readControl(kv), eff = control ? { ...e, ...overrides(control) } : e;
    let last: unknown = null;
    try { last = JSON.parse((await kv?.get("agent-autopilot:last")) || "null"); } catch { last = null; }
    // Without a saved selection the schedule does not trade, so report it as off.
    return reply({ schedule: agentSchedule(e), control, source: control ? "trade_desk" : "worker_defaults", enabled: control?.enabled === true, mode: eff.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live" ? "live" : "demo", liveBlockers: liveBlockers(e), last });
  }
  if (request.method !== "POST") return reply({ error: "method_not_allowed" }, 405);
  const auth = await authenticate(request, e), operator = isOperator(auth) || auth.open === true;
  if (!operator && !auth.scopes.has("paper")) return reply({ error: "unauthorized", message: "Open this page to start a demo session first." }, 401);
  if (!kv) return reply({ error: "storage_not_configured" }, 503);
  const body: any = await request.json().catch(() => null);
  if (!operator) {
    // The saved switch is shared by everyone, so a demo session may not start live trading or override live agents.
    const current = await readControl(kv);
    const liveNow = current ? current.enabled && current.mode === "live" : e.ETI_AGENT_AUTOPILOT_ENABLED === "true" && e.ETI_AGENT_AUTOPILOT_EXECUTION_MODE === "bitget_live";
    if (body?.mode === "live" || (body?.action !== "run" && liveNow)) return reply({ error: "live_requires_operator", message: liveNow ? "Agents are trading live. Changing that needs an administrator signed in with MFA. You can still run a demo cycle." : "Starting live agents needs an administrator signed in with MFA." }, 403);
    // Counted once per request. Cycles have their own allowance so the phone's loop does not block Start and Stop.
    const rl = await rateLimit(e, (body?.action === "run" ? "autorun:" : "autotrade:") + (auth.refs.paper || "anon"), body?.action === "run" ? 20 : 10, 600, Date.now());
    if (!rl.ok) return reply({ error: "rate_limited", message: "Too many requests; wait a few minutes." }, 429);
  }
  if (body?.action === "stop") {
    const previous = await readControl(kv);
    const control = { enabled: false, mode: previous?.mode ?? "demo", symbols: TRADING_SYMBOLS, styles: previous?.styles ?? ["day_trading"], leverage: previous?.leverage ?? 1, marginMode: previous?.marginMode ?? "isolated", updatedAt: new Date().toISOString() };
    await saveControl(kv, control);
    return reply({ ok: true, control });
  }
  if (body?.action === "sync") {
    // Applies a changed pair selection, style, leverage or margin mode to running agents. Never starts them or changes mode.
    const current = await readControl(kv);
    if (!current?.enabled) return reply({ ok: true, control: current });
    const control = parseControl({ ...current, ...body, mode: current.mode, enabled: true, updatedAt: new Date().toISOString() });
    if (!control) return reply({ error: "invalid_settings", message: "Keep at least one pair and one style." }, 400);
    const refused = await refusePairs(control);
    if (refused) return refused;
    await saveControl(kv, control);
    return reply({ ok: true, control });
  }
  if (body?.action !== "start" && body?.action !== "run") return reply({ error: "invalid_action" }, 400);
  const control = parseControl({ ...body, enabled: true, updatedAt: new Date().toISOString() });
  if (!control) return reply({ error: "invalid_settings", message: "Choose demo or live, at least one pair and at least one style." }, 400);
  if (control.mode === "live") {
    const blockers = liveBlockers(e);
    if (blockers.length) return reply({ error: "live_not_ready", message: "Live is blocked: " + blockers.join(", "), blockers }, 409);
    if (body.confirm !== "LIVE") return reply({ error: "confirmation_required", message: "Type LIVE to confirm real-money auto-trading." }, 400);
  }
  const refused = await refusePairs(control);
  if (refused) return refused;
  if (body.action === "start") {
    await saveControl(kv, control);
    return reply({ ok: true, control });
  }
  // "run" executes one immediate cycle per style with these settings; it does not change the saved schedule.
  const runEnv = { ...env, ...overrides(control) }, results = [];
  for (const style of control.styles) results.push(await runAgentAutopilotCycle(full(runEnv), { fetch: (r: Request) => main.fetch(r, runEnv) }, Date.now(), style));
  return reply({ ok: true, results });
}

export default {
  async fetch(request: Request, env: any): Promise<Response> {
    const url = new URL(request.url), path = url.pathname;
    if (path === "/api/autotrade") return autotrade(request, env);
    if (path.startsWith("/api/demo/")) return handleDemo(request, full(env));
    if (path === "/api/agents/phone-plan") return phonePlan(request, full(env), env, (r, scoped) => main.fetch(r, scoped));
    if (path === "/api/trade-desk/notifications") return tradeNotifications(request, full(env));
    if (path === "/notifications.js") return asset(NOTIFY_JS, "application/javascript");
    if (path === "/api/trade-desk/report") return tradeReport(request, full(env));
    if (path === "/trade-reports") return asset(REPORTS_HTML, "text/html");
    if (path === "/trade-reports.js") return asset(REPORTS_JS, "application/javascript");
    if (path === "/api/command") return commandCentre(request, full(env));
    if (path === "/api/trade-desk/intelligence") return tradeIntelligence(request, full(env));
    if (path === "/trade-intelligence") return asset(INTELLIGENCE_HTML, "text/html");
    if (path === "/trade-intelligence.js") return asset(INTELLIGENCE_JS, "application/javascript");
    if (path === "/trade-intelligence.css") return asset(INTELLIGENCE_CSS, "text/css");
    if (path === "/api/trade-desk/market") return reply(await marketStatus(url));
    if (path === "/api/trade-desk/limits") {
      const symbol = String(url.searchParams.get("symbol") ?? "").toUpperCase();
      if (!/^[A-Z0-9]{5,20}$/.test(symbol)) return reply({ error: "invalid_symbol" }, 400);
      const limits = await bitgetLimits(symbol);
      return limits ? reply(limits) : reply({ error: "limits_unavailable" }, 503);
    }
    if (path === "/trade-desk.js") return asset(TRADE_DESK_JS, "application/javascript");
    if (path === "/trade-desk.css") return asset(TRADE_DESK_CSS, "text/css");
    if (path === "/command.js") return asset(COMMAND_JS, "application/javascript");
    if (path === "/command.css") return asset(COMMAND_CSS, "text/css");
    if (path === "/agent-floor.js") return asset(AGENT_FLOOR_JS, "application/javascript");
    if (path === "/agent-floor.css") return asset(AGENT_FLOOR_CSS, "text/css");
    const response: Response = await main.fetch(request, env);
    const desk = path === "/terminal", floor = desk || ["/", "/pro", "/agents", "/agents/"].includes(path);
    if (!floor || !/^text\/html/i.test(response.headers.get("content-type") || "")) return response;
    const styles = '<link rel="stylesheet" href="/agent-floor.css">' + (desk ? '<link rel="stylesheet" href="/trade-desk.css"><link rel="stylesheet" href="/command.css">' : "");
    const scripts = '<script src="/agent-floor.js" defer></script>' + (desk ? '<script src="/trade-desk.js"></script><script src="/command.js"></script><script src="/notifications.js"></script>' : "");
    // The last </body> is the page's own: inline scripts may contain the same text earlier.
    let html = (await response.text()).replace("</head>", styles + "</head>");
    const end = html.lastIndexOf("</body>");
    html = end < 0 ? html + scripts : html.slice(0, end) + scripts + html.slice(end);
    const headers = new Headers(response.headers); headers.delete("content-length");
    return new Response(html, { status: response.status, headers });
  },
  async scheduled(event: { cron?: string }, env: any, ctx: { waitUntil(p: Promise<unknown>): void }) {
    const style = styleForCron(event.cron), kv = full(env).ETI_EXECUTION_LOG;
    if (!style || !kv) return main.scheduled(event, env, ctx);
    if (event.cron === "* * * * *") ctx.waitUntil(collectAlerts(full(env)));
    // TPSL only: every live position gets its trailing profit stop, and stop-loss orders are removed.
    if (event.cron === "* * * * *") ctx.waitUntil(enforceLiveTpsl(full(env)).catch(() => undefined));
    // Simulated stop and take-profit exits. Nothing here can reach an exchange.
    if (event.cron === "* * * * *") ctx.waitUntil(sweepDemoPositions(full(env), marketPrice(full(env))).catch((e) => console.error("demo", e instanceof Error ? e.message : e)));
    if (event.cron === "* * * * *") ctx.waitUntil(sessionsTick(full(env)).catch((e) => console.error("session", e instanceof Error ? e.message : e)));
    const off = { ...env, ETI_AGENT_AUTOPILOT_ENABLED: "false" };
    let control = null;
    try { control = await readControl(kv, true); }
    catch { return main.scheduled(event, off, ctx); } // unreadable switch: fail closed
    if (!control) return main.scheduled(event, off, ctx); // no pairs selected in the app: agents do not trade
    const next = { ...env, ...overrides(control) };
    if (!control.enabled || control.styles.includes(style)) return main.scheduled(event, next, ctx);
    // This style is not selected: keep its monitors running, skip its agents, and keep the other style's last result.
    const previous = await kv.get("agent-autopilot:last"), pending: Promise<unknown>[] = [];
    await main.scheduled(event, { ...next, ETI_AGENT_AUTOPILOT_ENABLED: "false" }, { waitUntil: (p) => { pending.push(p); } });
    ctx.waitUntil(Promise.allSettled(pending).then(() => previous ? kv.put("agent-autopilot:last", previous, { expirationTtl: 2592000 }) : undefined));
  },
};
