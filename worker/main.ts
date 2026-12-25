import { agentSchedule, MONITOR_HEARTBEAT } from "./agents/schedule.ts";
/**
 * Worker entrypoint. Layers, outermost first:
 *  -4. security headers (nonce CSP, nosniff, HSTS, ...) on every response
 *  -3. identity (/account, /api/identity/*), provider status (/providers, /api/providers/*), encrypted backup (/api/backup/*)
 *  -2.5 ETI Pro dashboard (/pro): neon dashboard that reads only live ETI endpoints; wallet page (/wallet): paper wallet from /api/portfolio/state
 *  -2. ETI DAILY INTELLIGENCE REPORT (/api/daily-report/*, /daily), read-only and analytical
 *  -1. ETI PRECISION SIGNAL ENGINE (/api/precision/*), read-only and analytical
 *   0. command centre (/command) and global-intelligence API (/api/intel/*)
 *   1. ETI algorithmic-intelligence API (/api/algo/*)
 *   1.5 multi-market intelligence (/api/markets/*, read-only planning endpoints; no quotes or orders)
 *   2. futures agents + gateway + monitor (/api/agents/futures/*, /api/futures/*, /agents/futures)
 *   3. multi-agent system (/api/agents/*, /agents)
 *   4. the existing application (worker/index.ts), left unchanged, which handles every other route.
 * Company management (/api/company/*, see docs/COMPANY.md) and corporate treasury (/api/treasury/*: immutable double-entry ledger with separate
 * actual and simulated environments) sit next to the journal in the core chain.
 * Scheduled events run only the six-agent Gold/GBP/EUR autopilot, portfolio and futures position maintenance,
 * mark-to-market/reconciliation, execution journaling, profit accounting and the daily report. Legacy autonomous
 * paper, Alpha, AOTI, universe, token-monitor and precision loops are not scheduled.
 */
import base from "./index.ts";
import { withD1KvCompatibility } from "./storage/d1-kv.ts";
import { withDefaultVars } from "./config/defaults.ts";
import { withAlgo } from "./algo/route.ts";

import { withAgents } from "./agents/route.ts";
import { scheduleAgentAutopilot } from "./agents/autopilot.ts";
import { withFutures } from "./agents/futures-route.ts";
import { withCommand } from "./command/route.ts";
import { scheduledAutopilotEnv } from "./trade-desk/control.ts";
import { withPrecision } from "./precision/route.ts";
import { withGainz } from "./gainz/route.ts";

import { withDailyReport } from "./daily/route.ts";
import { runDailyReportCycle } from "./daily/api.ts";
import { withPro } from "./pro/route.ts";
import { withWallet } from "./wallet/route.ts";
import { withChainView } from "./chain/routes.ts";
import { withChainBackend } from "./chain/backend.ts";
import { runFuturesMonitor } from "./futures-monitor.ts";








import { maintain as maintainAuth } from "./auth/session.ts";
import { runPortfolioCycle } from "./portfolio/routes.ts";
import { openStore } from "./portfolio/store.ts";
import { withElite } from "./elite/route.ts";
import { withJournal } from "./journal/route.ts";
import { withCompany } from "./company/route.ts";
import { withTreasury } from "./treasury/route.ts";
import { withProfit } from "./profit/route.ts";
import { runProfitCycle } from "./profit/engine.ts";
import { runJournalCycle } from "./journal/sync.ts";
import { withIdentity } from "./identity/routes.ts";
import { withProviders, runProviderProbe } from "./providers/routes.ts";
import { withBackup } from "./backup/routes.ts";
import { withWallets } from "./wallets/routes.ts";
import { withPerp, runPerpCycle } from "./perp/routes.ts";
import { handleMarketsApi } from "./markets-api.ts";
import { withSecurityHeaders } from "./security/headers.ts";
import { SMC_INTELLIGENCE_CSS, SMC_INTELLIGENCE_JS } from "./ui/smc-intelligence.ts";
import { withBybitAccount } from "./bybit/route.ts";
import { withBitget } from "./bitget/route.ts";
import { readOperationalConfig, isOperationalIntervalDue } from "./operational-config.ts";
import { runMarkToMarket, runPortfolioReconciliation } from "./operational-monitor.ts";




import { withAdvancedSmc } from "./analysis/advanced-smc-route.ts";
import { withForecastEngine } from "./analysis/forecast-route.ts";
import { withWhaleIntel } from "./analysis/whale-route.ts";
import { withStrategyLab } from "./analysis/strategy-lab-route.ts";
import { withCapitalGuardian } from "./analysis/capital-guardian-route.ts";
import { withExecutionEstimator } from "./analysis/execution-estimator-route.ts";
import { withAgentSupervisor } from "./analysis/agent-supervisor-route.ts";
import { withIntelligenceFusion } from "./analysis/intelligence-fusion-route.ts";



const withMarkets = (next: any) => ({ fetch: (request: Request, env: any) => handleMarketsApi(request, env) ?? next.fetch(request, env) });

// Layers are applied innermost first. Each step wraps the previous one, so the last entry is the outermost core layer.
// Written as a sequential chain (instead of one deeply nested expression) so that bracket balance can never break the build again.
const coreLayers: Array<(next: any) => any> = [
  withAgents,
  withFutures,
  withAlgo,
  withMarkets,
  withCommand,
  withPrecision,
  withGainz,
  withDailyReport,
  withPro,
  withWallet,
  withChainView,
  withChainBackend,
  withJournal,
  withCompany,
  withTreasury,
  withProfit,
  withElite,
];
const core: any = coreLayers.reduce((next: any, layer) => layer(next), base as any);

// Identity, provider status and backup sit in front of the application; the security-headers layer wraps everything (see docs/SECURITY.md).
const withSmc = (next: any) => ({ fetch: async (request: Request, env: any) => withSmcIntelligence(request, await next.fetch(request, env)) });
const outerLayers: Array<(next: any) => any> = [withIntelligenceFusion, withAgentSupervisor, withExecutionEstimator, withCapitalGuardian, withStrategyLab, withWhaleIntel, withForecastEngine, withAdvancedSmc, withBitget, withPerp, withWallets, withBackup, withProviders, withIdentity, withBybitAccount, withSmc, withSecurityHeaders];
const app: any = outerLayers.reduce((next: any, layer) => layer(next), core);
const inner: any = base;
const MONITOR_CRON = "* * * * *";


function withSmcIntelligence(request: Request, response: Response): Promise<Response> | Response {
  const path = new URL(request.url).pathname;
  if (path === "/smc-intelligence.js") return new Response(SMC_INTELLIGENCE_JS.replace(/^<script[^>]*>/, "").replace(/<[/]script>$/, ""), { headers: { "content-type": "application/javascript; charset=utf-8", "cache-control": "public, max-age=60", "x-content-type-options": "nosniff" } });
  if (path === "/smc-intelligence.css") return new Response(SMC_INTELLIGENCE_CSS.replace(/^<style[^>]*>/, "").replace(/<[/]style>$/, ""), { headers: { "content-type": "text/css; charset=utf-8", "cache-control": "public, max-age=300", "x-content-type-options": "nosniff" } });
  if (!["/", "/terminal", "/pro"].includes(path) || !/^text\/html/i.test(response.headers.get("content-type") || "")) return response;
  return response.text().then(html => {
    if (html.includes('id="eti-smci"')) { const headers = new Headers(response.headers); headers.delete("content-length"); return new Response(html, { status: response.status, statusText: response.statusText, headers }); }
    html = html.replace("</head>", '<link rel="stylesheet" href="/smc-intelligence.css"></head>');
    html = html.replace("</body>", '<script src="/smc-intelligence.js"></script></body>');
    const headers = new Headers(response.headers); headers.delete("content-length");
    return new Response(html, { status: response.status, statusText: response.statusText, headers });
  });
}

export default {
  fetch: async (request: Request, env: any) => app.fetch(request, withD1KvCompatibility(withDefaultVars(env))),
  async scheduled(event: { cron?: string }, env: any, ctx: { waitUntil(p: Promise<unknown>): void }) {
    env = withD1KvCompatibility(withDefaultVars(env));
    // One minute-level dispatcher runs all operational monitors without adding Cron Triggers.
    // MTM is independent of the agent cycle; reconciliation is an internal-ledger self-check,
    // not a claim that exchange accounts have been reconciled. Investor monitoring is read-only.
    if (event.cron === MONITOR_CRON) {
      const operational = readOperationalConfig(env);
      const monitorNow = Date.now();
      // Expired compatibility keys are ignored on reads and physically collected once daily.
      // This avoids turning every cache miss into a D1 DELETE while bounding storage growth.
      if (isOperationalIntervalDue(monitorNow, 86_400) && typeof env.ETI_EXECUTION_LOG?.pruneExpired === "function")
        ctx.waitUntil(env.ETI_EXECUTION_LOG?.pruneExpired?.(monitorNow).catch((e: unknown) => console.error("ETI agent KV cleanup failed", e instanceof Error ? e.message : e)));
      if (env.ETI_PORTFOLIO_DB && isOperationalIntervalDue(monitorNow, 86_400)) {
        const portfolioStore = openStore(env, "internal_paper");
        if (portfolioStore?.kind === "d1")
          ctx.waitUntil(portfolioStore.pruneExpiredKv(monitorNow).catch(e => console.error("ETI portfolio KV cleanup failed", e instanceof Error ? e.message : e)));
      }
      if (isOperationalIntervalDue(monitorNow, operational.monitoring.mtmIntervalSeconds))
        ctx.waitUntil(runMarkToMarket(env, monitorNow).catch(e => console.error("ETI MTM monitor failed", e instanceof Error ? e.message : e)));
      if (isOperationalIntervalDue(monitorNow, operational.monitoring.reconcileIntervalSeconds))
        ctx.waitUntil(runPortfolioReconciliation(env, monitorNow).catch(e => console.error("ETI internal reconciliation failed", e instanceof Error ? e.message : e)));
          }

    // Run the six portfolio-bound agents on the one-minute and fifteen-minute schedules.
    if (agentSchedule(env) === "auto") scheduleAgentAutopilot(event.cron, await scheduledAutopilotEnv(env), app, ctx);
    if (event.cron === MONITOR_CRON) {
      if (env.ETI_EXECUTION_LOG) ctx.waitUntil(env.ETI_EXECUTION_LOG.put(MONITOR_HEARTBEAT, JSON.stringify({ at: new Date().toISOString() }), { expirationTtl: 86400 }).catch(() => undefined));
      ctx.waitUntil(runFuturesMonitor(env).catch(() => undefined));
      ctx.waitUntil(runJournalCycle(env).then(() => undefined, () => undefined)); // journal backfill (throttled inside) and prediction evaluation
      ctx.waitUntil(runProfitCycle(env as any).then(() => undefined, e => console.error("profit cycle failed", e instanceof Error ? e.message : e))); // recognise confirmed simulated results and allocate (throttled inside)
      ctx.waitUntil(runPortfolioCycle(env).then(() => undefined, e => console.error("portfolio cycle failed", e instanceof Error ? e.message : e))); // match resting paper orders and exits on every closed 1m bar; sync testnet fills
      ctx.waitUntil(runPerpCycle(env).then(() => undefined, e => console.error("futures cycle failed", e instanceof Error ? e.message : e))); // match resting futures paper orders and liquidations; sync futures testnet fills
      return;
    }
    ctx.waitUntil(runProviderProbe(env).then(() => undefined, () => undefined)); // refresh provider status and data freshness
    ctx.waitUntil(maintainAuth(env, Date.now()).then(() => undefined, () => undefined)); // rotate an aged signing key, retire old ones
    // Non-agent autonomous trading and broad-universe research cycles are intentionally disabled.
    // Daily intelligence report: one stored report per UTC weekday (no-op when already generated, on weekends, before ETI_DAILY_HOUR_UTC, or without the KV binding).
    ctx.waitUntil(runDailyReportCycle(env, Date.now()).then(() => undefined, e => console.error("daily report failed", e instanceof Error ? e.message : e)));
    if (typeof inner.scheduled === "function") return inner.scheduled(event, env, ctx);
  },
};
