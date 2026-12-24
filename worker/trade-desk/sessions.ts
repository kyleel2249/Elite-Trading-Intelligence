/** One PDF per traded session, demo and live, combining every report and log. A session is an auto-trade run
 * (Start to Stop, split at UTC midnight); activity outside any run is grouped by UTC day. */
import { bitgetCreds } from "../bitget/api.ts";
import { oandaConfigured } from "../oanda.ts";
import { openStore } from "../portfolio/store.ts";
import { readControl, type Control } from "./control.ts";
import { cycleEvents, ledgerEvents, recordEvents, type FeedEvent } from "./feed.ts";
import { tradeHistory, type Trade } from "./history.ts";
import type { Report } from "./intelligence.ts";
import { orderHistory } from "./orders.ts";
import { inSession, isStyle, reportBody, totals } from "./reports.ts";
import { readRecords } from "./unknown.ts";

export type Mode = "demo" | "live";
export interface Session { id: string; mode: Mode; kind: "run" | "day"; from: number; to: number | null; symbols: string[]; styles: string[]; leverage: number | null }

const DAY = 86_400_000, SETTLE = 5 * 60_000, GIVE_UP = 60 * 60_000, MAX_BODY = 900_000, MAX_EVIDENCE = 200;
const OPEN = "session:open";
const dayStart = (t: number) => Math.floor(t / DAY) * DAY;
const iso = (t: number) => new Date(t).toISOString();
const utc = (t: number) => iso(t).replace("T", " ").slice(0, 19) + " UTC";
const parse = (raw: string | null) => { try { return JSON.parse(raw || "null"); } catch { return null; } };
const archiveKey = (mode: Mode, id: string) => `session-report:${mode}:${id}`;

async function names(kv: any, prefix: string): Promise<string[]> {
  const out: string[] = [];
  let cursor: string | undefined;
  for (let i = 0; i < 20; i++) {
    const page: any = await kv.list({ prefix, limit: 1000, ...(cursor ? { cursor } : {}) });
    out.push(...page.keys.map((k: any) => k.name));
    if (page.list_complete !== false || !page.cursor) break;
    cursor = page.cursor;
  }
  return out;
}

/** Brings the open session in line with the saved auto-trade switch. */
export async function syncSession(kv: any, control: Control | null, now = Date.now()): Promise<void> {
  let open: Session | null = parse(await kv.get(OPEN));
  const save = (s: Session) => kv.put(`session:${s.mode}:${s.id}`, JSON.stringify(s));
  const start = async (from: number) => {
    const c = control!, s: Session = { id: "run-" + iso(from), mode: c.mode, kind: "run", from, to: null, symbols: c.symbols, styles: c.styles, leverage: c.leverage };
    await save(s);
    await kv.put(OPEN, JSON.stringify(s));
    return s;
  };
  if (open) {
    const stop = !control?.enabled || control.mode !== open.mode, midnight = dayStart(open.from) + DAY;
    if (stop || now >= midnight) {
      await save({ ...open, to: Math.min(now, midnight) });
      await kv.put(OPEN, "null");
      open = !stop && control ? await start(dayStart(now)) : null;
    }
  }
  if (!open && control?.enabled) await start(now);
}

const runsFor = async (kv: any, mode: Mode): Promise<Session[]> => (await Promise.all((await names(kv, `session:${mode}:`)).map((k) => kv.get(k)))).map(parse).filter(Boolean);

/** Whether a moment belongs to the session: inside its window and, for a day group, outside every run. */
export function belongs(s: Session, runs: Session[], at: number, now = Date.now()): boolean {
  if (!(at >= s.from && at < (s.to ?? now + 1))) return false;
  return s.kind === "run" || !runs.some((r) => at >= r.from && at < (r.to ?? now + 1));
}
const daySession = (mode: Mode, from: number): Session => ({ id: "day-" + iso(from).slice(0, 10), mode, kind: "day", from, to: from + DAY, symbols: [], styles: [], leverage: null });

export async function listSessions(env: any, mode: Mode, now = Date.now()): Promise<Session[]> {
  const kv = env.ETI_EXECUTION_LOG, runs = await runsFor(kv, mode);
  const [history, records, archived] = await Promise.all([tradeHistory(env, mode), readRecords(kv).catch(() => []), names(kv, `session-report:${mode}:day-`)]);
  const stamps = [...history.trades.map((t) => t.closedAt), ...records.map((r) => r.record).filter((r: any) => (r.mode === "live") === (mode === "live")).map((r: any) => Date.parse(r.at))];
  const days = new Set<number>(stamps.filter((t) => Number.isFinite(t) && belongs(daySession(mode, dayStart(t)), runs, t, now)).map(dayStart));
  for (const k of archived) if (await kv.get(k)) days.add(Date.parse(k.slice(-10)));
  return [...runs, ...[...days].map((d) => daySession(mode, d))].sort((a, b) => b.from - a.from).slice(0, 300);
}

/** Evidence keys carry an inverted timestamp, so only entries from the session's window are fetched. */
async function evidence(kv: any, prefix: string, keep: (at: number) => boolean, warnings: string[]): Promise<Report[]> {
  const wanted = (await names(kv, prefix)).filter((k) => keep(9_999_999_999_999 - Number(k.slice(prefix.length, prefix.length + 13))));
  if (wanted.length > MAX_EVIDENCE) warnings.push(`only the newest ${MAX_EVIDENCE} of ${wanted.length} evidence entries were read`);
  return (await Promise.all(wanted.slice(0, MAX_EVIDENCE).map((k) => kv.get(k)))).flatMap((raw: any) => parse(raw) ?? []);
}

export async function sessionBody(env: any, s: Session, now = Date.now()): Promise<{ body: string; warnings: string[]; empty: boolean }> {
  const kv = env.ETI_EXECUTION_LOG, mode = s.mode, live = mode === "live", end = s.to ?? now;
  const runs = s.kind === "day" ? await runsFor(kv, mode) : [];
  const inside = (at: number) => belongs(s, runs, at, now);
  const warnings: string[] = [];
  const safe = async <T>(label: string, job: () => Promise<T>, none: T): Promise<T> => job().catch(() => { warnings.push(label + " could not be read"); return none; });

  const history = await safe("trade history", () => tradeHistory(env, mode), { at: now, trades: [] as Trade[], warnings: [] as string[] });
  warnings.push(...history.warnings);
  const trades = history.trades.filter((t) => inside(t.closedAt));
  const decisions = await safe("decision evidence", () => evidence(kv, `intel:${mode}:trade:`, (at) => at >= s.from - 900_000 && at < end, warnings), []);
  const cycles = await safe("cycle evidence", () => evidence(kv, `intel:${mode}:cycle:`, inside, warnings), []);
  const all = await safe("order records", () => readRecords(kv), []);
  const records: any[] = all.map((r) => r.record).filter((r: any) => (r.mode === "live") === live && inside(Date.parse(r.executedAt ?? r.at)));
  const finished = await safe("venue orders", () => orderHistory(env, mode), { orders: [], warnings: [] as string[] });
  warnings.push(...finished.warnings);
  const orders = finished.orders.filter((o) => o.at !== null && inside(o.at));

  const events: FeedEvent[] = records.flatMap((r) => recordEvents(r));
  await safe("agent cycle log", async () => {
    for (const k of await names(kv, "feed:cycle:")) {
      if (!inside(Date.parse(k.slice("feed:cycle:".length, "feed:cycle:".length + 24)))) continue;
      const c = parse(await kv.get(k));
      if (c && (c.mode === "bitget_live") === live) events.push(...cycleEvents(c));
    }
  }, undefined);
  if (!live) await safe("paper ledger", async () => { events.push(...ledgerEvents((await openStore(env, "internal_paper")?.ledger())?.ledger).filter((e) => inside(e.at))); }, undefined);
  const log = [...new Map(events.map((e) => [e.id, e])).values()].sort((a, b) => a.at - b.at);
  const alerts: any[] = (await safe("alerts", async () => parse(await kv.get("notify:list:" + mode)) ?? [], [] as any[])).filter((n: any) => inside(n.at)).sort((a: any, b: any) => a.at - b.at);

  const base = { from: s.from, to: s.to ?? now + 1, trades, decisions, rejected: cycles, records, warnings: [] as string[] };
  const part = (title: string, lines: string[]) => ["", "", "=== " + title + " ===", ...(lines.length ? lines : ["Nothing recorded for this session."])];
  const out = [
    `${mode.toUpperCase()} session ${s.id}`,
    `From ${utc(s.from)} to ${s.to ? utc(s.to) : utc(now) + " (still running)"}`,
    s.kind === "run" ? `Auto-trade run: ${s.styles.join(", ")} | ${s.symbols.join(", ")} | leverage ${s.leverage}x` : "Activity on this UTC day outside any recorded auto-trade run.",
    "Trades are counted in the session in which they closed.",
    ...(warnings.length ? ["INCOMPLETE DATA: " + [...new Set(warnings)].join("; ")] : []),
    ...part("Performance summary", [totals(trades), "Scalping: " + totals(trades.filter((t) => isStyle(t, "scalping"))), "Day trading: " + totals(trades.filter((t) => isStyle(t, "day_trading"))),
      "London hours: " + totals(trades.filter((t) => inSession(t.openedAt ?? t.closedAt, "london"))), "New York hours: " + totals(trades.filter((t) => inSession(t.openedAt ?? t.closedAt, "new_york")))]),
    ...part("Trades, agents and strategies", [reportBody({ ...base, type: "daily" })]),
    ...part("Rejected and blocked decisions", [reportBody({ ...base, type: "rejected" })]),
    ...part("Execution and exchange reconciliation", [reportBody({ ...base, type: "reconciliation" })]),
    ...part("Finished order log", orders.map((o) => `${utc(o.at!)} | ${o.venue} | ${o.symbol} ${o.side} ${o.type} | ${o.status} | requested ${o.requested ?? "?"} executed ${o.executed ?? "?"} at ${o.price ?? "?"} | ref ${o.clientOrderId || o.orderId} | ${o.agent}${o.reason ? " | " + o.reason : ""}`)),
    ...part("Activity log", log.map((e) => `${utc(e.at)} | ${e.kind} | ${e.title} | ${e.agent} | ${e.detail}`)),
    ...part("Alerts", alerts.map((n) => `${utc(n.at)} | ${n.level} | ${n.title} | ${n.body}`)),
  ].join("\n").replace(/ \u00b7 /g, " - ");
  const body = out.length > MAX_BODY ? out.slice(0, MAX_BODY) + "\n\nTRUNCATED: this session exceeds the report size limit." : out;
  return { body, warnings, empty: !trades.length && !records.length && !orders.length && !log.length && !cycles.length && !alerts.length };
}

/** A finished session is served from its saved copy, because logs and evidence expire. */
export async function sessionReport(env: any, mode: Mode, id: string, now = Date.now()): Promise<string | null> {
  const kv = env.ETI_EXECUTION_LOG, saved = await kv.get(archiveKey(mode, id));
  if (saved) return saved;
  const day = /^day-(\d{4}-\d{2}-\d{2})$/.exec(id), from = day ? Date.parse(day[1]) : NaN;
  const s: Session | null = day ? (Number.isFinite(from) ? daySession(mode, from) : null) : parse(await kv.get(`session:${mode}:${id}`));
  return s ? (await sessionBody(env, s, now)).body : null;
}

/** Cron, every minute: track the running session and save at most one finished session's report. */
export async function sessionsTick(env: any, now = Date.now()): Promise<void> {
  const kv = env.ETI_EXECUTION_LOG;
  if (!kv?.list) return;
  let control: Control | null;
  try { control = await readControl(kv, true); } catch { return; } // an unreadable switch must not close a session
  await syncSession(kv, control, now);
  const yesterday = dayStart(now - SETTLE) - DAY;
  for (const mode of ["demo", "live"] as const) {
    const done = new Set(await names(kv, `session-report:${mode}:`));
    const ids = (await names(kv, `session:${mode}:`)).map((k) => k.slice(`session:${mode}:`.length)).filter((id) => !done.has(archiveKey(mode, id))).sort();
    let next: Session | undefined;
    for (const id of ids) {
      const s: Session | null = parse(await kv.get(`session:${mode}:${id}`));
      if (s?.to && now - s.to >= SETTLE) { next = s; break; }
    }
    const usesVenue = mode === "demo" || bitgetCreds(env).complete || oandaConfigured(env);
    if (!next && usesVenue && !done.has(archiveKey(mode, daySession(mode, yesterday).id))) next = daySession(mode, yesterday);
    if (!next) continue;
    const report = await sessionBody(env, next, now);
    // Retry for an hour while a source is unreadable, then keep what there is, marked incomplete.
    if (report.warnings.length && now - next.to! < GIVE_UP) continue;
    // An empty marker stops a quiet day from being rebuilt every minute.
    await kv.put(archiveKey(mode, next.id), next.kind === "day" && report.empty && !report.warnings.length ? "" : report.body);
    return;
  }
}
