/**
 * What each agent is responsible for and how it operates in Demo and Live, rendered into /agents.
 * Thresholds are read from the engine's own constants so the page cannot drift from the code.
 */
import { AGENT_ROSTER } from "./types.ts";
import type { AgentId } from "./types.ts";
import { AGREEMENT_THRESHOLD, DISSENT_CONFIDENCE, MIN_PARTICIPANTS } from "./commander.ts";
import { DEFAULT_RISK_PARAMS as R } from "./controls.ts";
import { readAutopilotConfig } from "./autopilot.ts";

export interface AgentGuide { role: "Coordinator" | "Voting analyst" | "Control"; duties: string[]; method: string; demo: string; live: string }

const ANALYST_DEMO = "Its vote feeds the Commander. An agreed, risk-approved result can become a simulated or testnet order.";
const ANALYST_LIVE = "Same analysis on the same market data, shown as advice only. Its vote never sends a real-money order.";

export const AGENT_GUIDE: Record<AgentId, AgentGuide> = {
  commander: { role: "Coordinator", duties: ["Collect every agent report and reject malformed ones", "Weigh the votes and explain each disagreement", "Issue BUY, SELL or NO_TRADE"],
    method: `Needs at least ${MIN_PARTICIPANTS} voting agents and a weighted agreement of ±${AGREEMENT_THRESHOLD}. Also needs a confirmed liquidity-sweep, structure and fair-value-gap retest entry. Opposing views at confidence ${DISSENT_CONFIDENCE} or higher lower the final confidence.`,
    demo: "Its BUY or SELL is what the demo order route acts on, and only after the Risk Manager approves.", live: "Its decision is a recommendation for a person to read. It has no live order route." },
  quant: { role: "Voting analyst", duties: ["Measure drift, volatility and tail risk", "Detect trending or mean-reverting conditions", "Compare with a benchmark when one is given"],
    method: "t-statistic of the last 100 returns, variance ratio, lag-1 autocorrelation and 20-bar z-score. Needs 60 candles.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  technical: { role: "Voting analyst", duties: ["Read trend, momentum and market structure", "Find support, resistance and breakouts", "Supply the entry and stop used in a trade proposal"],
    method: "EMA 20/50/200, RSI, MACD, swing structure, 20-bar breakout, fair-value-gap and liquidity-sweep checks. Needs 60 candles.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  fundamental: { role: "Voting analyst", duties: ["Judge tokenomics and valuation", "Flag dilution and holder concentration"],
    method: "CoinGecko supply and market-cap data, plus any valuation figures sent with the request. Abstains with fewer than two usable inputs.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  macro: { role: "Voting analyst", duties: ["Read rates, the dollar, liquidity and volatility", "State whether the backdrop supports risk assets"],
    method: "FRED series (needs FRED_API_KEY) or indicators sent with the request. Abstains with fewer than two.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  crypto: { role: "Voting analyst", duties: ["Read order-book liquidity and trade flow", "Assess on-chain flows and contract risks when supplied"],
    method: "Spread, depth, book imbalance and recent aggressor delta. On-chain metrics only if sent with the request; without them confidence is capped at 0.25.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  news: { role: "Voting analyst", duties: ["Score fresh headlines", "Watch for high-impact events"],
    method: "Word-list sentiment over CoinDesk and Cointelegraph headlines from the last 48 hours, weighted by age. Event calendars must be sent with the request.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  researcher: { role: "Voting analyst", duties: ["Apply published trading methods to current prices"],
    method: "Simplified readings of Donchian 20 (Turtle), Connors RSI(2), the 200-bar rule and the Minervini trend template. Carries the lowest voting weight.", demo: ANALYST_DEMO, live: ANALYST_LIVE },
  risk: { role: "Control", duties: ["Approve, shrink or reject every proposal", "Size the position", "Block trades on stale data, thin books or loss limits"],
    method: `${R.maxRiskPerTradePct}% equity risk per trade, ${R.maxPositionPctEquity}% maximum position, ${R.dailyLossLimitPct}% daily loss stop, ${R.maxDrawdownPct}% drawdown stop, ${R.maxOpenRiskPct}% open-risk budget, ${R.maxSpreadBps} bps maximum spread, reward to risk at least ${R.minRewardRisk}. Its rejection cannot be overridden.`,
    demo: "Binding veto. No approval means no demo order.", live: "Does NOT check manual Bitget live orders. Those use the gateway's own limits (kill switch, maximum quantity and notional, fresh data)." },
  execution: { role: "Control", duties: ["Build the limit-order ticket", "Refuse tickets that fail any safety gate"],
    method: "Requires a broker, client order ID, risk confirmation, an agent or an authorised session, audit log and the kill switch off. Spot SELL needs an existing position.",
    demo: "Sends to ETI Internal Paper, Alpaca Paper or Binance Spot Testnet. Futures plans go to Binance Futures Testnet.", live: "Cannot build a live ticket. Live Bitget orders are placed by a person from the main dashboard." },
  auditor: { role: "Control", duties: ["Score recorded decisions against later prices", "Lower the weight of inaccurate agents"],
    method: "Replays candles with the stop assumed first. Needs 20 resolved trades per agent before weights change.",
    demo: "Scores recorded agent decisions, including autopilot ones. Fees and slippage are ignored.", live: "Does not score real fills or live profit and loss." },
  security: { role: "Control", duties: ["Spot manipulation and scam signs", "Detect stale or disagreeing price feeds", "Flag unsafe configuration"],
    method: "Volume spikes, extreme candles, thin or walled books, provider price gaps and token contract flags.",
    demo: "High severity blocks the trade; medium severity halves its size.", live: "Its warnings are advice. They do not block a manual live order." },
};

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;");
const items = (l: string[]) => l.map((x) => "<li>" + esc(x) + "</li>").join("");
const mode = (m: "demo" | "live", text: string) => `<div class='m-${m}'><span class='badge ${m}'>${m === "demo" ? "Demo" : "Live"}</span> ${esc(text)}</div>`;

export function agentCardsHtml(): string {
  return AGENT_ROSTER.map((a) => {
    const g = AGENT_GUIDE[a.id];
    return `<article class='card' id='agent-${a.id}'><h3>${a.number}. ${esc(a.name)}</h3><span class='badge'>${g.role}</span><p>${esc(a.mandate)}</p>`
      + `<b>Responsibilities</b><ul>${items(g.duties)}</ul><b>How it works</b><p class='mut'>${esc(g.method)}</p>${mode("demo", g.demo)}${mode("live", g.live)}`
      + (a.externalDataRequired ? `<p class='mut'>Data: ${esc(a.externalDataRequired)}</p>` : "")
      + `<div class='result' data-agent='${a.id}'><span class='badge no_data'>not run yet</span></div></article>`;
  }).join("");
}

export function workflowHtml(): string {
  const c = readAutopilotConfig({} as never);
  const demo = [
    "Live market data is read from the exchange providers.",
    "Voting analysts (2 to 8) report; agents without data abstain.",
    "Security screens the market and the Auditor adjusts weights.",
    `The Commander looks for agreement of ±${AGREEMENT_THRESHOLD} from ${MIN_PARTICIPANTS} or more analysts and a confirmed entry setup.`,
    "The Risk Manager approves and sizes the trade, or vetoes it.",
    "The Execution Specialist sends a simulated or testnet order. No real money moves.",
    `Autopilot repeats this every 5 minutes, into ETI Internal Paper only. It also needs a liquidity/FVG gate and strategy agreement. Code defaults: confidence ${c.minConfidence}, agreement ${c.minAgreement}, ${c.minStrategyAgreement} of 4 strategies, at most ${c.maxPositions} positions. The configured values are shown under Status.`,
  ];
  const live = [
    "The agents run the same analysis, as advice only.",
    "No agent and no autopilot can place a real-money order.",
    "A person places a Bitget live order from the main dashboard, with no sign-in, within the public size limits.",
    "The live gateway requires live trading enabled, verified Worker egress, Bitget credentials, an audit log and the kill switch off.",
    "It enforces maximum quantity, maximum notional, fresh market data and unique order IDs. The agent Risk Manager is not part of that path.",
  ];
  return `<div class='grid two'><section class='card m-demo'><h3><span class='badge demo'>Demo</span> Paper and testnet</h3><ol>${items(demo)}</ol></section>`
    + `<section class='card m-live'><h3><span class='badge live'>Live</span> Real money</h3><ol>${items(live)}</ol></section></div>`;
}
