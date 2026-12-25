import test from "node:test";
import assert from "node:assert/strict";
import { handleAuth } from "./auth/routes.ts";
import { handleExecution } from "./execution.ts";
import { handlePaper } from "./algo/paper-api.ts";
import { POLICY, authenticate, issueSession, loadRing, verifyToken } from "./auth/session.ts";

const ORIGIN = "https://eti.test", T0 = 1_800_000_000_000;
class MemKV { m = new Map<string, string>();
  async get(k: string) { return this.m.get(k) ?? null; } async put(k: string, v: string) { this.m.set(k, v); } async delete(k: string) { this.m.delete(k); }
  async list({ prefix, limit = 1000 }: { prefix: string; limit?: number }) { return { keys: [...this.m.keys()].filter(k => k.startsWith(prefix)).sort().slice(0, limit).map(name => ({ name })) }; } }
const SECRETS = { ALPACA_API_KEY: "AKTESTKEY123456", ALPACA_SECRET_KEY: "alpaca-secret-value-xyz", BINANCE_API_KEY: "binance-key-abcdef", BINANCE_SECRET_KEY: "binance-secret-value-uvw" };
const mkEnv = (extra: Record<string, unknown> = {}) => ({ ETI_EXECUTION_LOG: new MemKV(), ETI_READINESS_GATE: "off", ETI_EXECUTION_TOKEN: "master-token-value-0123456789", ...extra }) as any;
let clock = T0; const deps = () => ({ now: () => clock, fetchImpl: brokerFetch as any });
let alpacaStatus = 200, binanceStatus = 200, brokerCalls: string[] = [];
async function brokerFetch(u: any, init?: any): Promise<Response> {
  const url = String(u); brokerCalls.push(init?.method ? init.method + " " + url : "GET " + url);
  const j = (b: unknown, s = 200) => new Response(JSON.stringify(b), { status: s });
  // Stand-in paper/testnet brokers: they answer the account, position, symbol and order endpoints the Worker's in-process safeguards read.
  if (url.includes("paper-api.alpaca.markets")) {
    if (alpacaStatus !== 200) return j({ message: "forbidden" }, alpacaStatus);
    if (url.endsWith("/orders")) return j({ id: "alp-1", status: "accepted" });
    if (url.includes("/v2/positions/")) return j({ message: "position does not exist" }, 404);
    return j({ status: "ACTIVE", buying_power: "1000000" });
  }
  if (url.includes("data.alpaca.markets")) return j({ trade: { p: 50 } });
  if (url.includes("testnet.binance.vision")) {
    if (binanceStatus !== 200) return j({ code: -2015, msg: "Invalid API-key" }, binanceStatus === 401 ? 401 : 400);
    const path = new URL(url).pathname;
    if (path.endsWith("/exchangeInfo")) return j({ symbols: [{ symbol: "XAUUSDT", baseAsset: "XAU", quoteAsset: "USDT", status: "TRADING" }] });
    if (path.endsWith("/ticker/price")) return j({ price: "50000" });
    if (path.endsWith("/order")) return j({ orderId: 77 });
    return j({ canTrade: true, balances: [{ asset: "USDT", free: "1000000" }, { asset: "XAU", free: "10" }] });
  }
  return j({}, 404);
}
const jar = (res: Response) => { const o: Record<string, string> = {}; for (const c of (res.headers as any).getSetCookie?.() ?? []) { const [kv] = c.split(";"); const i = kv.indexOf("="); o[kv.slice(0, i)] = kv.slice(i + 1); } return o; };
const cookieHeader = (c: Record<string, string>) => Object.entries(c).filter(([, v]) => v).map(([k, v]) => k + "=" + v).join("; ");
const hdr = (cookies: Record<string, string> = {}, extra: Record<string, string> = {}) => ({ origin: ORIGIN, "content-type": "application/json", ...(Object.keys(cookies).length ? { cookie: cookieHeader(cookies) } : {}), ...extra });
const post = (path: string, body: unknown, headers: Record<string, string>) => new Request(ORIGIN + path, { method: "POST", headers, body: JSON.stringify(body) });
const session = async (env: any, environment: string, cookies: Record<string, string> = {}) => { const r = await handleAuth(post("/api/auth/session", { environment }, hdr(cookies)), env, deps()); return { r, body: await r.json() as any, cookies: { ...cookies, ...jar(r) } }; };
let seq = 0; // each default order has its own quantity so the duplicate-order guard (identical order inside its window) stays active
const order = (over: Record<string, unknown> = {}, id = "eti" + Math.random().toString(36).slice(2, 12) + "abcd") => ({ broker: "eti_paper", symbol: "XAUUSDT", side: "buy", type: "market", quantity: 0.001 + (++seq) * 1e-6, strategyId: "intraday", interval: "15m", clientOrderId: id, riskConfirmed: true, executionSource: { actorType: "manual_user", actorId: "gold_day_long", sourceName: "test", strategyId: "intraday" }, ...over });
const exec = async (env: any, body: unknown, headers: Record<string, string>, path = "/api/orders") => { const r = await handleExecution(post(path, body, headers), env, { now: () => clock, fetchImpl: brokerFetch as any, priceOf: async () => 50_000 }); return { r, body: await r.json() as any }; };
const reset = () => { clock = T0; alpacaStatus = 200; binanceStatus = 200; brokerCalls = []; };

test("provisioning: a random key ring is generated server-side, kept in KV, and never returned", async () => {
  reset(); const a = mkEnv(), b = mkEnv();
  const ra = (await loadRing(a, T0)).ring, rb = (await loadRing(b, T0)).ring;
  assert.equal(ra.current.v, 1); assert.notEqual(ra.current.key, rb.current.key, "independent random keys");
  assert.equal(Buffer.from(ra.current.key, "base64url").length, 32);
  assert.equal((await loadRing(a, T0 + 1000)).ring.current.key, ra.current.key, "stable until rotation");
  const s = await session(a, "paper"); const all = JSON.stringify(s.body) + JSON.stringify([...s.r.headers].filter(([k]) => k !== "set-cookie"));
  assert.ok(!all.includes(ra.current.key) && !all.includes(s.cookies.eti_paper), "no key or token in response bodies/headers");
});

test("provisioning: a Cloudflare secret takes precedence and nothing is written to KV", async () => {
  reset(); const env = mkEnv({ ETI_SESSION_SECRET: "s".repeat(40) });
  const s = await session(env, "paper"); assert.equal(s.r.status, 201);
  assert.equal(await env.ETI_EXECUTION_LOG.get("auth:keyring"), null);
  const st = await (await handleAuth(new Request(ORIGIN + "/api/auth/status"), env, deps())).json() as any; assert.equal(st.signingKey.source, "secret");
  assert.ok(!JSON.stringify(st).includes("s".repeat(40)));
});

test("internal paper session starts automatically: HttpOnly Secure SameSite=Strict cookie, token never in the body", async () => {
  reset(); const env = mkEnv(); const { r, body, cookies } = await session(env, "paper");
  assert.equal(r.status, 201); assert.equal(body.environment, "paper"); assert.equal(body.fallback, null);
  const raw = (r.headers as any).getSetCookie()[0]; assert.match(raw, /HttpOnly/); assert.match(raw, /Secure/); assert.match(raw, /SameSite=Strict/); assert.match(raw, /Path=\//);
  assert.ok(cookies.eti_paper.startsWith("eti1.")); assert.ok(!JSON.stringify(body).includes(cookies.eti_paper));
  assert.ok(body.expiresAt > T0 && body.refreshAfter < body.expiresAt);
  const f = await exec(env, order(), hdr(cookies)); assert.equal(f.r.status, 201, JSON.stringify(f.body)); assert.equal(f.body.mode, "internal_paper"); assert.equal(f.body.exchangeOrderPlaced, false); assert.equal(f.body.simulated, true);
  assert.deepEqual(brokerCalls, [], "no exchange contacted in internal paper mode");
});

test("sessions are only issued to same-origin requests; live can never be issued", async () => {
  reset(); const env = mkEnv();
  const cross = await handleAuth(post("/api/auth/session", { environment: "paper" }, { origin: "https://evil.example", "content-type": "application/json" }), env, deps()); assert.equal(cross.status, 403);
  const none = await handleAuth(post("/api/auth/session", { environment: "paper" }, { "content-type": "application/json" }), env, deps()); assert.equal(none.status, 403);
  const live = await session(env, "live"); assert.equal(live.r.status, 403); assert.equal(live.body.error, "live_trading_disabled_by_design"); assert.deepEqual(live.cookies, {});
  assert.equal((await session(env, "bogus")).r.status, 400);
});

test("every order is authenticated server-side: no cookie, tampered, wrong-origin and garbage tokens are rejected", async () => {
  reset(); const env = mkEnv(); const { cookies } = await session(env, "paper"), tok = cookies.eti_paper;
  assert.equal((await exec(env, order(), hdr())).r.status, 401);
  const parts = tok.split("."); parts[6] = parts[6].slice(0, -2) + (parts[6].endsWith("AA") ? "BB" : "AA");
  assert.equal((await exec(env, order(), hdr({ eti_paper: parts.join(".") }))).r.status, 401, "bad signature");
  parts[3] = "x".repeat(24); assert.equal((await exec(env, order(), hdr({ eti_paper: tok.split(".").slice(0, 3).concat("x".repeat(24), ...tok.split(".").slice(4)).join(".") }))).r.status, 401, "unknown session id");
  assert.equal((await exec(env, order(), hdr({ eti_paper: "garbage" }))).r.status, 401);
  assert.equal((await exec(env, order(), { ...hdr(cookies), origin: "https://evil.example" })).r.status, 401, "CSRF: cookie from another origin does not authenticate a write");
  assert.equal((await exec(env, order(), hdr({}, { authorization: "Bearer wrong" }))).r.status, 401);
  assert.equal((await exec(env, order(), hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN }))).r.status, 201, "master token still works");
});

test("server-side validation still applies to authenticated orders", async () => {
  reset(); const env = mkEnv(); const { cookies } = await session(env, "paper"), h = hdr(cookies);
  for (const bad of [{ side: "hold" }, { quantity: -1 }, { quantity: "1" }, { symbol: "bad symbol!" }, { riskConfirmed: false }, { clientOrderId: "short" }, { executionSource: undefined }, { type: "limit" }, { type: "market", limitPrice: 5 }])
    assert.ok([400].includes((await exec(env, order(bad as any), h)).r.status), JSON.stringify(bad));
  assert.equal((await exec(env, order({ quantity: 1000 }), h)).r.status, 403, "max quantity");
  { const rest = await exec(env, order({ type: "limit", limitPrice: 40_000 }), h); assert.equal(rest.r.status, 202, "a non-marketable limit now rests in the internal book"); assert.equal(rest.body.fill, null); assert.equal(rest.body.order.status, "open"); }
  const ok = await exec(env, order({ type: "limit", limitPrice: 60_000 }), h); assert.equal(ok.r.status, 201); assert.ok(ok.body.fill.price <= 60_000);
  const id = "dup" + "a".repeat(12); assert.equal((await exec(env, order({}, id), h)).r.status, 201); assert.equal((await exec(env, order({}, id), h)).r.status, 409);
  assert.equal((await handleExecution(post("/api/orders", order(), h), { ...env, ETI_KILL_SWITCH: "true" }, { now: () => clock })).status, 423);
  assert.equal((await handleExecution(post("/api/orders", order(), h), env, { now: () => clock, priceOf: async () => null })).status, 503, "no price: refuse, do not invent one");
});

test("expiry: a token stops working at its expiry and the cookie lifetime matches", async () => {
  reset(); const env = mkEnv(); const { cookies } = await session(env, "paper");
  clock = T0 + POLICY.paper.ttlSec * 1000 - 1000; assert.equal((await exec(env, order(), hdr(cookies))).r.status, 201);
  clock = T0 + POLICY.paper.ttlSec * 1000 + 1000; assert.equal((await exec(env, order(), hdr(cookies))).r.status, 401);
  const v = await verifyToken(env, cookies.eti_paper, "paper", clock); assert.deepEqual(v, { ok: false, reason: "expired" });
});

test("refresh issues a new token, revokes the old one, and stops at the absolute lifetime", async () => {
  reset(); const env = mkEnv(); let { cookies } = await session(env, "paper"); const first = cookies.eti_paper;
  clock = T0 + 10 * 60_000;
  const rr = await handleAuth(post("/api/auth/refresh", { environment: "paper" }, hdr(cookies)), env, deps()); assert.equal(rr.status, 200);
  const next = jar(rr).eti_paper; assert.ok(next && next !== first); const rb = await rr.json() as any; assert.ok(!JSON.stringify(rb).includes(next));
  assert.equal((await exec(env, order(), hdr({ eti_paper: first }))).r.status, 401, "old token revoked");
  assert.equal((await exec(env, order(), hdr({ eti_paper: next }))).r.status, 201);
  // walk the chain to the absolute limit
  let cur = next; for (let t = clock; t < T0 + POLICY.paper.absoluteSec * 1000 - 60_000; t += 20 * 60_000) { clock = t + 20 * 60_000; const r = await handleAuth(post("/api/auth/refresh", { environment: "paper" }, hdr({ eti_paper: cur })), env, deps()); if (r.status !== 200) break; cur = jar(r).eti_paper; }
  clock = T0 + POLICY.paper.absoluteSec * 1000 - 10_000; const last = await handleAuth(post("/api/auth/refresh", { environment: "paper" }, hdr({ eti_paper: cur })), env, deps());
  assert.equal(last.status, 401, "no refresh past the absolute lifetime");
  assert.equal((await handleAuth(post("/api/auth/refresh", { environment: "paper" }, hdr()), env, deps())).status, 401, "no session");
});

test("revocation: own session, epoch revoke-all by master, and master-only authority", async () => {
  reset(); const env = mkEnv(); const a = await session(env, "paper"), b = await session(env, "paper");
  const rv = await handleAuth(post("/api/auth/revoke", { environment: "paper" }, hdr(a.cookies)), env, deps()); assert.equal(rv.status, 200);
  assert.equal((await exec(env, order(), hdr(a.cookies))).r.status, 401); assert.equal((await exec(env, order(), hdr(b.cookies))).r.status, 201, "other sessions unaffected");
  assert.equal((await handleAuth(post("/api/auth/revoke", { environment: "all" }, hdr(b.cookies)), env, deps())).status, 400, "a session cannot revoke all");
  const all = await handleAuth(post("/api/auth/revoke", { environment: "all" }, hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN })), env, deps()); assert.equal(all.status, 200);
  assert.equal((await exec(env, order(), hdr(b.cookies))).r.status, 401, "epoch bump invalidated every session");
  const fresh = await session(env, "paper"); assert.equal((await exec(env, order(), hdr(fresh.cookies))).r.status, 201, "new sessions work after revoke-all");
});

test("rotation: new key signs new tokens, old tokens survive until expiry, retired keys stop validating; secret-held keys rotate by replacing the secret", async () => {
  reset(); const env = mkEnv(); const a = await session(env, "paper");
  const rot = await handleAuth(post("/api/auth/rotate", {}, hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN })), env, deps()); assert.equal(rot.status, 200); assert.equal((await rot.json() as any).signingKey.version, 2);
  assert.equal((await handleAuth(post("/api/auth/rotate", {}, hdr(a.cookies)), env, deps())).status, 401, "sessions cannot rotate keys");
  assert.equal((await exec(env, order(), hdr(a.cookies))).r.status, 201, "token from the previous key still valid");
  const b = await session(env, "paper"); assert.equal((await exec(env, order(), hdr(b.cookies))).r.status, 201);
  // age the key ring past retirement: the old key is dropped and its tokens die with it
  const ring = JSON.parse(await env.ETI_EXECUTION_LOG.get("auth:keyring")); ring.previous[0].retireAt = T0 - 1; await env.ETI_EXECUTION_LOG.put("auth:keyring", JSON.stringify(ring));
  assert.equal((await exec(env, order(), hdr(a.cookies))).r.status, 401, "retired key no longer validates");
  assert.equal((await exec(env, order(), hdr(b.cookies))).r.status, 201);
  // automatic rotation by age
  const old = JSON.parse(await env.ETI_EXECUTION_LOG.get("auth:keyring")); old.current.createdAt = T0 - 8 * 86400_000; await env.ETI_EXECUTION_LOG.put("auth:keyring", JSON.stringify(old));
  assert.equal((await loadRing(env, T0)).ring.current.v, 3, "key older than ETI_KEY_ROTATION_DAYS rotates by itself");
  // secret mode
  const se = mkEnv({ ETI_SESSION_SECRET: "k".repeat(40) }); const sc = await session(se, "paper");
  assert.equal((await handleAuth(post("/api/auth/rotate", {}, hdr({}, { authorization: "Bearer " + se.ETI_EXECUTION_TOKEN })), se, deps())).status, 409);
  const se2 = { ...se, ETI_SESSION_SECRET: "n".repeat(40), ETI_SESSION_SECRET_PREVIOUS: "k".repeat(40) };
  assert.equal((await exec(se2, order(), hdr(sc.cookies))).r.status, 201, "previous secret keeps sessions alive during the changeover");
  assert.equal((await exec({ ...se, ETI_SESSION_SECRET: "n".repeat(40) }, order(), hdr(sc.cookies))).r.status, 401, "dropping the previous secret invalidates them");
});

test("environment isolation: internal paper and exchange-testnet sessions remain separate", async () => {
  reset(); const env = mkEnv(SECRETS); const paper = await session(env, "paper"); const both = await session(env, "testnet", paper.cookies);
  assert.equal(both.body.environment, "testnet"); assert.ok(both.cookies.eti_paper && both.cookies.eti_testnet && both.cookies.eti_paper !== both.cookies.eti_testnet);
  const paperOrder = await exec(env, order(), hdr(paper.cookies)); assert.equal(paperOrder.r.status, 201);
  const wrong = await exec(env, order(), hdr({ eti_testnet: both.cookies.eti_testnet })); assert.equal(wrong.r.status, 403); assert.equal(wrong.body.required_session, "paper");
  assert.equal((await exec(env, order(), hdr({ eti_paper: both.cookies.eti_testnet }))).r.status, 401);
  const hp = await (await handleExecution(new Request(ORIGIN + "/api/execution/history", { headers: hdr(paper.cookies) }), env, { now: () => clock })).json() as any;
  const ht = await (await handleExecution(new Request(ORIGIN + "/api/execution/history", { headers: hdr({ eti_testnet: both.cookies.eti_testnet }) }), env, { now: () => clock })).json() as any;
  assert.ok(hp.records.length >= 1 && hp.records.every((r: any) => r.environment === "internal_paper"));
  assert.equal(ht.records.length, 0, "no new exchange-testnet entries are allowed");
  assert.equal((await handleExecution(new Request(ORIGIN + "/api/execution/history?environment=exchange_testnet", { headers: hdr(paper.cookies) }), env, { now: () => clock })).status, 403);
  assert.equal((await handlePaper(new Request(ORIGIN + "/api/paper/status", { headers: hdr({ eti_testnet: both.cookies.eti_testnet }) }), env, deps())).status, 403);
  assert.equal((await handlePaper(new Request(ORIGIN + "/api/paper/status", { headers: hdr(paper.cookies) }), env, deps())).status, 200);
});

test("live trading requires the assigned agent and Bitget gates; legacy live switches do not enable it", async () => {
  reset(); const env = mkEnv({ ...SECRETS, ETI_LIVE_TRADING_ENABLED: "true" }); const paper = await session(env, "paper");
  const live = order({ broker: "bitget", bitgetMarket: "usdt-futures", clientOrderId: "eti0123456789abcdef", strategyId: "intraday", liveConfirmed: true,
    executionSource: { actorType: "automation", actorId: "gold_day_long", sourceName: "Gold day trader", strategyId: "intraday" }, interval: "15m" });
  const sessionAttempt = await exec(env, live, hdr(paper.cookies), "/api/orders/live");
  assert.equal(sessionAttempt.r.status, 403, "a normal session cannot impersonate a trusted agent or operator");
  const master = await exec(env, live, hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN }), "/api/orders/live");
  assert.ok([423, 503].includes(master.r.status), "the old ETI_LIVE_TRADING_ENABLED flag cannot enable Bitget live trading");
  const wrongAgent = await exec(env, { ...live, executionSource: { actorType: "automation", actorId: "legacy-agent", sourceName: "legacy" } }, hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN }), "/api/orders/live");
  assert.equal(wrongAgent.r.status, 403);
  assert.ok(!brokerCalls.some(c => c.includes("api.alpaca.markets") || c.includes("api.binance.com")), "no legacy live endpoint contacted");
  for (const p of ["/api/withdraw", "/api/withdrawals", "/api/transfer", "/api/orders/withdraw", "/api/auth/withdraw"]) {
    const r = p.startsWith("/api/auth") ? await handleAuth(post(p, {}, hdr(paper.cookies)), env, deps()) : await handleExecution(post(p, {}, hdr(paper.cookies)), env, { now: () => clock });
    assert.equal(r.status, 404, p);
  }
  const st = await (await handleAuth(new Request(ORIGIN + "/api/auth/status"), env, deps())).json() as any;
  assert.equal(st.environments.live.sessionsIssued, false); assert.equal(st.withdrawalsAndTransfers, "not implemented");
});

test("exchange-testnet credentials may be inspected, but legacy Binance/Alpaca entries are retired", async () => {
  reset(); const env = mkEnv(SECRETS); const t = await session(env, "testnet");
  assert.equal(t.r.status, 201); assert.equal(t.body.environment, "testnet"); assert.equal(t.body.fallback, null);
  assert.ok(brokerCalls.some(c => c.includes("/v2/account")) && brokerCalls.some(c => c.includes("/api/v3/account")), "credentials were validated read-only");
  const alpaca = await exec(env, order({ broker: "alpaca" }), hdr(t.cookies));
  const binance = await exec(env, order({ broker: "binance" }), hdr(t.cookies));
  assert.equal(alpaca.r.status, 410); assert.equal(binance.r.status, 410);
  assert.ok(!brokerCalls.some(c => c.startsWith("POST")), "no new testnet order was submitted");
});

test("missing exchange credentials fall back to internal paper; legacy broker orders remain retired", async () => {
  reset(); const env = mkEnv(); const t = await session(env, "testnet");
  assert.equal(t.r.status, 201); assert.equal(t.body.environment, "paper"); assert.equal(t.body.requested, "testnet"); assert.equal(t.body.fallback.reason, "exchange_credentials_missing"); assert.match(t.body.notices[0], /INTERNAL PAPER/); assert.ok(!t.cookies.eti_testnet);
  const paperOrder = await exec(env, order(), hdr(t.cookies)); assert.equal(paperOrder.r.status, 201); assert.equal(paperOrder.body.mode, "internal_paper");
  const legacy = await exec(env, order({ broker: "binance" }), hdr(t.cookies)); assert.equal(legacy.r.status, 410);
  assert.ok(!brokerCalls.some(c => c.startsWith("POST")), "no exchange order was sent");
});

test("invalid exchange credentials are reported but never used for new legacy broker entries", async () => {
  reset(); alpacaStatus = 401; binanceStatus = 401; const env = mkEnv(SECRETS); const t = await session(env, "testnet");
  assert.equal(t.body.environment, "paper"); assert.equal(t.body.fallback.reason, "exchange_credentials_invalid");
  const status = await (await handleAuth(new Request(ORIGIN + "/api/auth/status", { headers: hdr(t.cookies) }), env, deps())).json() as any;
  assert.equal(status.environments.exchange_testnet.brokers.alpaca.status, "invalid");
  assert.equal(status.environments.exchange_testnet.brokers.binance.status, "invalid");
  const legacy = await exec(env, order({ broker: "binance" }), hdr(t.cookies)); assert.equal(legacy.r.status, 410);
  assert.ok(!brokerCalls.some(c => c.startsWith("POST")));
});

test("master-token API clients cannot revive legacy Binance/Alpaca entries with paper fallback", async () => {
  reset(); const env = mkEnv(); const m = hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN });
  const strict = await exec(env, order({ broker: "binance" }), m); assert.equal(strict.r.status, 410);
  const opt = await exec(env, order({ broker: "alpaca", fallbackToPaper: true }), m); assert.equal(opt.r.status, 410);
  const paper = await exec(env, order(), m); assert.equal(paper.r.status, 201); assert.equal(paper.body.mode, "internal_paper");
});

test("secrets, tokens and keys never appear in responses, status or stored records", async () => {
  reset(); const env = mkEnv({ ...SECRETS, ETI_SESSION_SECRET: undefined }); const t = await session(env, "testnet"), p = await session(env, "paper", t.cookies);
  const out: string[] = [JSON.stringify(t.body), JSON.stringify(p.body)];
  for (const [b, c] of [["alpaca", t.cookies], ["binance", t.cookies]] as const) out.push(JSON.stringify((await exec(env, order({ broker: b }), hdr(c))).body));
  out.push(JSON.stringify((await exec(env, order(), hdr(p.cookies))).body));
  out.push(JSON.stringify(await (await handleAuth(new Request(ORIGIN + "/api/auth/status?validate=1", { headers: hdr(p.cookies) }), env, deps())).json()));
  out.push(JSON.stringify(await (await handleExecution(new Request(ORIGIN + "/api/execution/status"), env)).json()));
  out.push(JSON.stringify(await (await handleExecution(new Request(ORIGIN + "/api/execution/history", { headers: hdr({}, { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN }) }), env, { now: () => clock })).json()));
  const records = [...env.ETI_EXECUTION_LOG.m.entries()].filter(([k]) => !k.startsWith("auth:keyring")).map(([, v]) => v);
  const ring = JSON.parse(env.ETI_EXECUTION_LOG.m.get("auth:keyring")); const sensitive = [...Object.values(SECRETS), env.ETI_EXECUTION_TOKEN, t.cookies.eti_testnet, p.cookies.eti_paper, ring.current.key];
  for (const s of sensitive) { assert.ok(s, "fixture"); for (const o of [...out, ...records]) assert.ok(!o.includes(s), "leak of " + s.slice(0, 6) + "…"); }
  const sidOf = (tok: string) => tok.split(".")[3]; for (const o of out) assert.ok(!o.includes(sidOf(t.cookies.eti_testnet)), "raw session id is not exposed");
  const audit = JSON.parse(records.find(r => r.includes('"environment":"internal_paper"'))!); assert.match(audit.auth.sessionRef, /^[0-9a-f]{12}$/); assert.equal(audit.auth.kind, "session");
});

test("the dashboard script contains no secret handling: cookie-based, no token storage, no inputs in internal paper mode", async () => {
  const { default: app } = await import("./index.ts"); const html = await (await (app as any).fetch(new Request(ORIGIN + "/"), mkEnv())).text();
  const script = html.slice(html.indexOf("<script>"));
  assert.ok(!/localStorage|sessionStorage|document\.cookie/.test(script.replace(/sessionStorage\.getItem\('alpha_/g, "")), "no browser storage of credentials");
  assert.ok(!html.includes("ETI_SESSION_SECRET") && !html.includes("BINANCE_SECRET_KEY") && !html.includes(SECRETS.ALPACA_SECRET_KEY));
  assert.ok(html.includes("/api/auth/session") && html.includes("/api/auth/refresh") && html.includes('credentials:\'same-origin\''));
  assert.ok(html.includes('id="authBanner"') && html.includes('value="eti_paper"'));
});

test("status reports environments without secrets and honours ETI_AUTO_SESSIONS", async () => {
  reset(); const env = mkEnv(SECRETS); const st = await (await handleAuth(new Request(ORIGIN + "/api/auth/status"), env, deps())).json() as any;
  assert.equal(st.autoSessions, "paper_testnet"); assert.equal(st.environments.internal_paper.authentication, "automatic_session"); assert.equal(st.environments.live.status, "disabled");
  assert.equal(st.environments.exchange_testnet.brokers.alpaca.status, "unverified", "no validation call unless a session asks for one");
  const off = mkEnv({ ETI_AUTO_SESSIONS: "off" }); assert.equal((await session(off, "paper")).r.status, 403);
  const pOnly = mkEnv({ ...SECRETS, ETI_AUTO_SESSIONS: "paper" }); const s = await session(pOnly, "testnet"); assert.equal(s.body.environment, "paper"); assert.equal(s.body.fallback.reason, "testnet_sessions_disabled_by_ETI_AUTO_SESSIONS");
  const nokv = { ETI_EXECUTION_TOKEN: "x".repeat(30) } as any; assert.equal((await handleAuth(new Request(ORIGIN + "/api/auth/status"), nokv, deps())).status, 503);
});

test("session issuance and per-session order flow are rate limited", async () => {
  reset(); const env = mkEnv(); let last = 0; for (let i = 0; i < 31; i++) last = (await session(env, "paper")).r.status; assert.equal(last, 429);
  const env2 = mkEnv(); const s = await session(env2, "paper"); let status = 0; for (let i = 0; i < 61; i++) status = (await exec(env2, order(), hdr(s.cookies))).r.status; assert.equal(status, 429);
});

test("authenticate() recognises master and sessions independently", async () => {
  reset(); const env = mkEnv(); const i = await issueSession(env, "paper", "ref", T0);
  const a = await authenticate(new Request(ORIGIN + "/x", { headers: { authorization: "Bearer " + i.token } }), env, T0); assert.deepEqual([...a.scopes], ["paper"]); assert.equal(a.master, false);
  const m = await authenticate(new Request(ORIGIN + "/x", { headers: { authorization: "Bearer " + env.ETI_EXECUTION_TOKEN } }), env, T0); assert.equal(m.master, true); assert.equal(m.scopes.size, 0);
  assert.equal((await authenticate(new Request(ORIGIN + "/x"), env, T0)).master, false);
});

test("provisioning script generates strong secrets, never prints them, never handles exchange keys", async () => {
  const { spawnSync } = await import("node:child_process"); const { generate, plan } = await import("../scripts/provision-secrets.mjs");
  const a = generate(), b = generate(); assert.notEqual(a, b); assert.ok(Buffer.from(a, "base64url").length >= 32);
  assert.deepEqual(plan(["--session-secret", "--execution-token", "--alpaca-api-key"]), ["ETI_SESSION_SECRET", "ETI_EXECUTION_TOKEN"]);
  const r = spawnSync("node", ["scripts/provision-secrets.mjs", "--session-secret", "--execution-token", "--dry-run"], { encoding: "utf8", cwd: new URL("..", import.meta.url).pathname });
  assert.equal(r.status, 0); assert.match(r.stdout, /would set ETI_SESSION_SECRET/); assert.ok(!/[A-Za-z0-9_-]{43,}/.test(r.stdout), "no secret value printed");
});
