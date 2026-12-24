/** Trade notifications: built by comparing the exchange or paper book with the last observed one, plus recorded execution events. */
export interface Note { id: string; at: number; level: "info" | "warning" | "critical"; title: string; body: string }
export interface Snapshot { at: number; positions: Record<string, any>; seen: string[]; down: string | null }
const money = (v: unknown) => (typeof v === "number" && Number.isFinite(v) ? (v >= 0 ? "+" : "") + v.toFixed(2) : "not reported");
const price = (v: unknown) => (v == null || v === "" ? "not reported" : String(v));
const describe = (p: any) => `${p.agent}. ${p.symbol} ${p.side === "short" ? "SELL (short)" : "BUY (long)"}, size ${p.size}`;

export function diff(prev: Snapshot | null, book: any, events: any[], pending: any[], now: number): { next: Snapshot; notes: Note[] } {
  const notes: Note[] = [], down: string | null = book?.error ? String(book.error) : null;
  const add = (id: string, level: Note["level"], title: string, body: string) => notes.push({ id, at: now, level, title, body });
  const positions: Record<string, any> = down ? { ...(prev?.positions ?? {}) } : {};
  if (down && !prev?.down) add("down:" + now, "critical", "Exchange disconnected", down);
  if (!down && prev?.down) add("up:" + now, "info", "Exchange connection restored", "Account data is being read again.");
  for (const p of book?.positions ?? []) {
    const old = prev?.positions[p.key], tpsl = [p.tpsl?.summary, p.stop, p.target].join("|"), notional = Math.abs(p.size * p.entry);
    let reported = old?.reported ?? p.pnl;
    if (prev && !old) add(`open:${p.key}:${now}`, "info", "Trade opened · " + p.symbol, `${describe(p)} at ${price(p.entry)}. P&L ${money(p.pnl)}.`);
    if (old && old.size !== p.size) add(`size:${p.key}:${now}`, "info", "Position size changed · " + p.symbol, `${describe(p)} (was ${old.size}) at ${price(p.entry)}. P&L ${money(p.pnl)}.`);
    if (old && old.tpsl !== tpsl) add(`tpsl:${p.key}:${now}`, p.tpsl?.state === "active" ? "info" : "warning", "TPSL updated · " + p.symbol, `${describe(p)}. ${p.tpsl?.summary}. Stop ${price(p.stop)}, target ${price(p.target)}.`);
    // Only a move of 1% of position value since the last alert is worth interrupting for.
    if (old && typeof p.pnl === "number" && typeof reported === "number" && notional > 0 && Math.abs(p.pnl - reported) >= notional * 0.01) { add(`pnl:${p.key}:${now}`, "info", "Position P&L changed · " + p.symbol, `${describe(p)}. Now ${price(p.mark)}. P&L ${money(p.pnl)}.`); reported = p.pnl; }
    positions[p.key] = { symbol: p.symbol, side: p.side, size: p.size, entry: p.entry, agent: p.agent, tpsl, reported: reported ?? p.pnl };
  }
  // A failed read never counts as a closure.
  if (prev && !down) for (const [key, p] of Object.entries(prev.positions)) if (!positions[key]) {
    if ((book?.warnings ?? []).length) { positions[key] = p; continue; }
    const c = (book?.closed ?? []).find((x: any) => x.symbol === p.symbol && Number(x.at ?? x.closedAt) >= prev.at - 60_000);
    add(`close:${key}:${now}`, "info", "Trade closed · " + p.symbol, `${describe(p)}, entry ${price(p.entry)}, exit ${price(c?.exit ?? c?.exitPrice)}. Realised P&L ${money(c ? Number(c.pnl ?? c.net) : null)}.`);
  }
  const seen = new Set(prev?.seen ?? []);
  const problems = [
    ...events.filter((e) => e.kind === "Execution failure").map((e) => ({ id: e.id, at: e.at, title: /unknown/i.test(e.title) ? "Execution warning" : "Order rejected", level: /unknown/i.test(e.title) ? "critical" : "warning", body: `${e.agent}. ${e.symbol ?? ""} ${e.detail}` })),
    ...pending.filter((o) => o.status === "Execution unknown" && o.submittedAt && now - o.submittedAt > 300_000).map((o) => ({ id: "reconcile:" + o.key, at: o.submittedAt, title: "Position reconciliation failed", level: "critical", body: `${o.agent}. ${o.symbol} ${o.side} is still unconfirmed. Reconcile it under Pending orders.` })),
  ];
  for (const e of problems) if (!seen.has(e.id)) { seen.add(e.id); if (prev && now - e.at < 86_400_000) add(e.id, e.level as Note["level"], e.title, e.body); }
  return { next: { at: now, positions, seen: [...seen].slice(-300), down }, notes };
}

const read = async (kv: any, key: string, fallback: any) => { try { return JSON.parse((await kv.get(key)) || "null") ?? fallback; } catch { return fallback; } };
const b64 = (b: ArrayBuffer | Uint8Array | string) => btoa(typeof b === "string" ? b : String.fromCharCode(...new Uint8Array(b as ArrayBuffer))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const EC = { name: "ECDSA", namedCurve: "P-256" };

/** The Web Push signing key is created once and kept server-side. */
export async function vapid(kv: any): Promise<{ publicKey: string; jwk: JsonWebKey }> {
  const held = await read(kv, "notify:vapid", null);
  if (held) return held;
  const pair: any = await crypto.subtle.generateKey(EC, true, ["sign", "verify"]);
  const made = { publicKey: b64((await crypto.subtle.exportKey("raw", pair.publicKey)) as ArrayBuffer), jwk: (await crypto.subtle.exportKey("jwk", pair.privateKey)) as JsonWebKey };
  await kv.put("notify:vapid", JSON.stringify(made));
  return made;
}

export const pushHost = (url: string) => { try { const u = new URL(url); return u.protocol === "https:" && /(^|\.)(fcm\.googleapis\.com|push\.services\.mozilla\.com|push\.apple\.com|notify\.windows\.com)$/.test(u.hostname); } catch { return false; } };

/** Payload-free push: no trade data leaves through the push service; the service worker fetches it with the user's session. */
export async function sendPush(kv: any, mode: string, fetcher: typeof fetch = fetch) {
  const subs: any[] = await read(kv, "notify:subs", []);
  if (!subs.some((s) => s.mode === mode)) return;
  const keys = await vapid(kv), key = await crypto.subtle.importKey("jwk", keys.jwk, EC, false, ["sign"]), gone = new Set<string>();
  await Promise.all(subs.filter((s) => s.mode === mode).map(async (s) => {
    const unsigned = b64(JSON.stringify({ typ: "JWT", alg: "ES256" })) + "." + b64(JSON.stringify({ aud: new URL(s.endpoint).origin, exp: Math.floor(Date.now() / 1000) + 3600, sub: "https://github.com/kyleel2249/Sigmael-Auto-Trade" }));
    const signature = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, key, new TextEncoder().encode(unsigned));
    const r = await fetcher(s.endpoint, { method: "POST", headers: { authorization: `vapid t=${unsigned}.${b64(signature)}, k=${keys.publicKey}`, ttl: "3600", urgency: "high" } }).catch(() => null);
    if (r && (r.status === 404 || r.status === 410)) gone.add(s.endpoint);
  }));
  if (gone.size) await kv.put("notify:subs", JSON.stringify(subs.filter((s) => !gone.has(s.endpoint))));
}

export async function collect(kv: any, mode: "demo" | "live", load: () => Promise<{ book: any; events: any[]; pending: any[] }>, now = Date.now()): Promise<Note[]> {
  const prev: Snapshot | null = await read(kv, "notify:state:" + mode, null), { book, events, pending } = await load();
  const { next, notes } = diff(prev, book, events, pending, now);
  if (!prev || JSON.stringify({ ...prev, at: 0 }) !== JSON.stringify({ ...next, at: 0 }) || now - prev.at > 600_000) await kv.put("notify:state:" + mode, JSON.stringify(next));
  if (notes.length) {
    await kv.put("notify:list:" + mode, JSON.stringify([...notes, ...(await read(kv, "notify:list:" + mode, []))].slice(0, 100)));
    await sendPush(kv, mode);
  }
  return notes;
}
export const listNotes = (kv: any, mode: string): Promise<Note[]> => read(kv, "notify:list:" + mode, []);

export async function subscribe(kv: any, mode: string, endpoint: string, on: boolean): Promise<boolean> {
  if (!pushHost(endpoint)) return false;
  const rest = ((await read(kv, "notify:subs", [])) as any[]).filter((s) => !(s.endpoint === endpoint && s.mode === mode));
  await kv.put("notify:subs", JSON.stringify((on ? [...rest, { endpoint, mode }] : rest).slice(-20)));
  return true;
}
