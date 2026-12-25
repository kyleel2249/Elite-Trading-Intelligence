import { AGENT_ROSTER } from "./types.ts";
import { tradingAssignmentByAgentId } from "./portfolio-config.ts";

/** Read-only web notice. Trading controls exist only in the native Kotlin Android client. */
const cards = AGENT_ROSTER.map((agent) => {
  const assignment = tradingAssignmentByAgentId(agent.id);
  if (!assignment) return "";
  return `
  <article class="agent">
    <h2>${agent.name}</h2>
    <p class="id">${agent.id}</p>
    <p>${assignment.role} · ${assignment.side} · ${assignment.interval}</p>
    <p>${assignment.portfolioLabel} · ${assignment.strategy}</p>
    <p>${agent.mandate}</p>
    <p>${agent.responsibilities.join(" · ")}</p>
    <p>${agent.inputs.join(" · ")}</p>
  </article>`;
}).join("");

export const DASHBOARD_HTML = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Sigmael Auto Trade</title>
<style>
:root{color-scheme:dark;font-family:system-ui,sans-serif;background:#0b0e12;color:#e5e7eb}
body{margin:0;padding:24px}.wrap{width:100%;max-width:1920px;margin:auto}.notice{padding:18px;border:1px solid #34404c;border-radius:12px;background:#141a22;margin:18px 0}
h1{font-size:24px;margin:0 0 8px}.muted{color:#9ca3af;line-height:1.5}.agents{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px}
.agent{padding:16px;border:1px solid #26313c;border-radius:10px;background:#111820}.agent h2{font-size:16px;margin:0 0 6px}.agent p{font-size:13px;line-height:1.45;margin:5px 0}.id{color:#7dd3fc;font-family:monospace}
</style></head><body><main class="wrap">
<h1>Sigmael Auto Trade</h1>
<section class="notice"><strong>Native Android trading client</strong><p class="muted">Browser trading and browser-based agent controls are retired. Use the Kotlin Android app for account access, agent monitoring and trading. This page is a read-only roster.</p>
<p class="muted">Only Gold (XAUUSDT), GBP (GBPUSDUSDT) and EUR (EURUSDUSDT) are active. Each has one LONG day trader (15m) and one SHORT scalper (1m), bound to its assigned strategy.</p></section>
<section class="agents" aria-label="Six active portfolio agents">${cards}</section>
</main></body></html>`;
