/**
 * Public agent cards and operating model. Only six portfolio-bound traders are registered.
 * Shared risk, security, execution and audit controls are platform services.
 */
import { AGENT_ROSTER } from "./types.ts";
import { DEFAULT_RISK_PARAMS as R } from "./controls.ts";
import { readAutopilotConfig } from "./autopilot.ts";

export interface AgentGuide { role: "Portfolio trader"; duties: string[]; method: string; demo: string; live: string }

export const AGENT_GUIDE: Record<string, AgentGuide> = {
  gold_day_long: {
    role: "Portfolio trader",
    duties: ["Trade XAUUSDT only", "Open LONG positions only", "Run the assigned Gold intraday strategy on 15-minute candles"],
    method: "Dedicated Gold day-trading assignment. The Worker validates market data, liquidity/FVG confirmation, strategy alignment and risk before an order can be created.",
    demo: "Can open an internal-paper long when the paper ledger, data and risk checks approve.",
    live: "Can open a Bitget USDT-futures long only when every live gate is satisfied.",
  },
  gold_scalper_short: {
    role: "Portfolio trader",
    duties: ["Trade XAUUSDT only", "Open SHORT positions only", "Run the assigned Gold intraday strategy on one-minute candles"],
    method: "Dedicated Gold scalping assignment. The role cannot open longs or trade another portfolio.",
    demo: "Short entries are skipped in internal paper mode because the paper ledger is long-only.",
    live: "Can open a Bitget USDT-futures short only when every live gate is satisfied.",
  },
  gbp_day_long: {
    role: "Portfolio trader",
    duties: ["Trade GBPUSDUSDT only", "Open LONG positions only", "Run the assigned GBP swing strategy on 15-minute candles"],
    method: "Dedicated GBP day-trading assignment. No symbol or strategy overrides are accepted.",
    demo: "Can open an internal-paper long when the paper ledger, data and risk checks approve.",
    live: "Can open a Bitget USDT-futures long only when every live gate is satisfied.",
  },
  gbp_scalper_short: {
    role: "Portfolio trader",
    duties: ["Trade GBPUSDUSDT only", "Open SHORT positions only", "Run the assigned GBP swing strategy on one-minute candles"],
    method: "Dedicated GBP scalping assignment. The role cannot open longs or trade another portfolio.",
    demo: "Short entries are skipped in internal paper mode because the paper ledger is long-only.",
    live: "Can open a Bitget USDT-futures short only when every live gate is satisfied.",
  },
  eur_day_long: {
    role: "Portfolio trader",
    duties: ["Trade EURUSDUSDT only", "Open LONG positions only", "Run the assigned EUR position strategy on 15-minute candles"],
    method: "Dedicated EUR day-trading assignment. No symbol or strategy overrides are accepted.",
    demo: "Can open an internal-paper long when the paper ledger, data and risk checks approve.",
    live: "Can open a Bitget USDT-futures long only when every live gate is satisfied.",
  },
  eur_scalper_short: {
    role: "Portfolio trader",
    duties: ["Trade EURUSDUSDT only", "Open SHORT positions only", "Run the assigned EUR position strategy on one-minute candles"],
    method: "Dedicated EUR scalping assignment. The role cannot open longs or trade another portfolio.",
    demo: "Short entries are skipped in internal paper mode because the paper ledger is long-only.",
    live: "Can open a Bitget USDT-futures short only when every live gate is satisfied.",
  },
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
    "Only three portfolios are enabled: Gold XAUUSDT, GBP GBPUSDUSDT and EUR EURUSDUSDT.",
    "Each portfolio has exactly two dedicated agents: a 15-minute day trader LONG and a one-minute scalper SHORT.",
    "Each pair has one assigned strategy; neither agent can trade another pair or select another strategy.",
    "The Worker validates the market, liquidity/FVG gate, strategy signal, exchange state and independent risk approval before execution.",
    "Day traders can place internal-paper long entries. Short-only scalpers are skipped in paper mode because the paper ledger does not model short positions.",
    `Configured confidence threshold: ${c.minConfidence}; agreement threshold: ${c.minAgreement}; maximum concurrent portfolio positions: ${c.maxPositions}.`,
  ];
  const live = [
    "The same six portfolio-bound agents can place live Bitget USDT-futures orders in their assigned directions.",
    "Day traders open LONG positions; scalpers open SHORT positions. No agent can reverse its assigned side.",
    "Live execution requires the live enablement flag, verified Worker egress, complete Bitget credentials, durable execution audit storage and an inactive kill switch.",
    `${R.maxRiskPerTradePct}% maximum risk per trade, ${R.maxPositionPctEquity}% maximum position and ${R.dailyLossLimitPct}% daily loss stop remain enforced by the risk service.`,
    "Exchange state, duplicate-order protection, protective stops and reconciliation are checked before and after execution.",
  ];
  return `<div class='grid two'><section class='card m-demo'><h3><span class='badge demo'>Demo</span> Internal paper</h3><ol>${items(demo)}</ol></section>`
    + `<section class='card m-live'><h3><span class='badge live'>Live</span> Bitget futures</h3><ol>${items(live)}</ol></section></div>`;
}
