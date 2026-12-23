/** Saved auto-trade switch set from the trade page. It overrides the autopilot variables; every existing risk gate still applies. */
import { bitgetCreds } from "../bitget/api.ts";
import { normalizePair } from "./instruments.ts";

export const CONTROL_KEY = "autotrade:control";
export type Style = "scalping" | "day_trading";
export interface Control { enabled: boolean; mode: "demo" | "live"; symbols: string[]; styles: Style[]; updatedAt: string }

export function parseControl(v: any): Control | null {
  if (!v || (v.mode !== "demo" && v.mode !== "live")) return null;
  const symbols = [...new Set((Array.isArray(v.symbols) ? v.symbols : []).map((s: unknown) => normalizePair(String(s))))].filter((s): s is string => s !== null).slice(0, 30);
  const styles = (["scalping", "day_trading"] as const).filter((s) => Array.isArray(v.styles) && v.styles.includes(s));
  if (!symbols.length || !styles.length) return null;
  return { enabled: v.enabled === true, mode: v.mode, symbols, styles, updatedAt: String(v.updatedAt ?? "") };
}

export async function readControl(kv: { get(k: string): Promise<string | null> } | undefined, strict = false): Promise<Control | null> {
  try {
    const raw = await kv?.get(CONTROL_KEY);
    if (!raw) return null;
    const control = parseControl(JSON.parse(raw));
    if (!control) throw new Error("invalid_control");
    return control;
  } catch (e) { if (strict) throw e; return null; }
}

export const overrides = (c: Control): Record<string, string> => ({
  ETI_AGENT_AUTOPILOT_ENABLED: String(c.enabled),
  ETI_AGENT_AUTOPILOT_EXECUTION_MODE: c.mode === "live" ? "bitget_live" : "internal_paper",
  ETI_AGENT_AUTOPILOT_SYMBOLS: c.symbols.join(","),
});

export function liveBlockers(env: any): string[] {
  return [
    env.ETI_KILL_SWITCH === "true" && "kill switch on",
    env.ETI_BITGET_LIVE_ENABLED !== "true" && "ETI_BITGET_LIVE_ENABLED is not true",
    env.ETI_BITGET_EGRESS_VERIFIED !== "true" && "ETI_BITGET_EGRESS_VERIFIED is not true",
    !bitgetCreds(env).complete && "Bitget API credentials missing",
    !env.ETI_EXECUTION_TOKEN && "ETI_EXECUTION_TOKEN missing",
  ].filter(Boolean) as string[];
}

export const styleForCron = (cron?: string): Style | null => cron === "* * * * *" ? "scalping" : cron === "*/15 * * * *" ? "day_trading" : null;
