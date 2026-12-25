// Runs the whole portfolio suite against the D1 backend (SQLite-backed shim), then D1-specific checks.
process.env.PF_BACKEND = "d1";
await import("./portfolio.test.ts");
import test from "node:test";
import assert from "node:assert/strict";
import { PortfolioStore, importKvToD1, openStore, SCHEMA, storageConfigured } from "./portfolio/store.ts";
import { sqliteD1 } from "./portfolio/testing.ts";
import { handlePortfolio } from "./portfolio/routes.ts";
import { placeInternal } from "./portfolio/engine.ts";
import { D1KvAdapter } from "./storage/d1-kv.ts";
import { buildInsertBatch, buildVerifyQuery, chunkRows, queryResults } from "../scripts/migrate-agent-kv.mjs";
import { chunkRows as chunkMarketRows } from "../scripts/migrate-market-catalogue.mjs";

class MemKV { m = new Map<string, string>();
  async get(k: string) { return this.m.get(k) ?? null; } async put(k: string, v: string) { this.m.set(k, v); } async delete(k: string) { this.m.delete(k); }
  async list({ prefix, limit = 1000 }: { prefix: string; limit?: number }) { return { keys: [...this.m.keys()].filter(k => k.startsWith(prefix)).sort().slice(0, limit).map(name => ({ name })) }; } }
const ev = (id: string, at: number): any => ({ id, at, t: "init", startingBalance: 10, currency: "USDT" });

test("[d1] schema is idempotent, duplicate ids are ignored by the primary key, head counter moves, order is (at, id)", async () => {
  const db = sqliteD1(), st = new PortfolioStore(db, "internal_paper"), h0 = await st.head(); assert.equal(h0, "none");
  assert.equal(await st.append(ev("b", 20)), true);
  const afterFirstAppend = await st.head();
  assert.equal(await st.append(ev("b", 20)), false, "same id again: ignored");
  assert.equal(await st.head(), afterFirstAppend, "duplicate event does not write/increment the D1 head");
  assert.equal(await st.append(ev("a", 20)), true); assert.equal(await st.append(ev("c", 10)), true);
  assert.equal((await st.events()).events.map((e: any) => e.id).join(","), "c,a,b");
  assert.notEqual(await st.head(), h0);
  for (const s of SCHEMA) await db.prepare(s).run(); // re-applying the migration is harmless
  assert.equal((await new PortfolioStore(db, "exchange_testnet").events()).events.length, 0, "streams are per environment");
});

test("[d1] a failed batch rolls back: no event without its head bump", async () => {
  const db = sqliteD1(), st = new PortfolioStore(db, "internal_paper"); await st.append(ev("x", 1));
  const real = db.batch.bind(db); (db as any).batch = async (ss: any[]) => real([...ss, db.prepare("INSERT INTO no_such_table VALUES (1)")]);
  await assert.rejects(() => st.append(ev("y", 2))); (db as any).batch = real;
  assert.deepEqual((await st.events()).events.map((e: any) => e.id), ["x"]);
});

test("[d1] kv helper honours expiry; polling reads one row while nothing changed", async () => {
  const db = sqliteD1(), st = new PortfolioStore(db, "internal_paper");
  await st.kvPut("a", { n: 1 }); assert.deepEqual(await st.kvGet("a", null), { n: 1 }); assert.equal(await st.kvGet("missing", "fb"), "fb");
  await db.prepare("UPDATE pf_kv SET exp = 1 WHERE k = 'a'").run(); assert.equal(await st.kvGet("a", "gone"), "gone", "expired value is not returned");
  await st.append(ev("p", 5)); await st.ledgerFast(); const n = db.queries.length; const r = await st.ledgerFast(); assert.equal(r.cached, true);
  assert.deepEqual(db.queries.slice(n).map(q => q.slice(0, 19)), ["SELECT v FROM pf_kv"], "only the head row is read");
});

test("[d1] openStore prefers D1, falls back to KV, and reports unconfigured", async () => {
  assert.equal(openStore({ ETI_PORTFOLIO_DB: sqliteD1(), ETI_EXECUTION_LOG: new MemKV() }, "internal_paper")!.kind, "d1");
  assert.equal(openStore({ ETI_EXECUTION_LOG: new MemKV() }, "internal_paper")!.kind, "kv");
  assert.equal(openStore({}, "internal_paper"), null); assert.equal(storageConfigured({}), false);
});

test("[d1] end to end through the API: state says d1; migration from KV is master-only and idempotent", async () => {
  const kv = new MemKV(), env: any = { ETI_EXECUTION_LOG: kv, ETI_EXECUTION_TOKEN: "master-token-value-0123456789", ETI_PAPER_START_BALANCE: "100000", ETI_PAPER_SLIPPAGE_BPS: "0" };
  const deps = { now: () => 1_800_000_000_000, priceOf: async () => 50_000 };
  // history written while only KV existed
  await placeInternal(env, deps, { clientOrderId: "kvorder0001", symbol: "XAUUSDT", side: "buy", type: "market", qty: 1 }, deps.now());
  const kvLedger = (await openStore(env, "internal_paper")!.ledger()).ledger; assert.equal(kvLedger.positions.XAUUSDT.qty, 1);
  env.ETI_PORTFOLIO_DB = sqliteD1();
  const call = async (path: string, token?: string, body?: unknown) => { const r = await handlePortfolio(new Request("https://eti.test" + path, { method: body ? "POST" : "GET", headers: { "content-type": "application/json", ...(token ? { authorization: "Bearer " + token } : {}) }, body: body ? JSON.stringify(body) : undefined }), env, deps); return { r, b: await r.json() as any }; };
  assert.equal((await call("/api/portfolio/state?environment=internal_paper", env.ETI_EXECUTION_TOKEN)).b.positions.length, 0, "D1 starts empty");
  assert.equal((await call("/api/portfolio/migrate-to-d1", undefined, { environment: "internal_paper" })).r.status, 401);
  const m1 = await call("/api/portfolio/migrate-to-d1", env.ETI_EXECUTION_TOKEN, { environment: "internal_paper" }); assert.equal(m1.r.status, 200); assert.ok(m1.b.written >= 3, JSON.stringify(m1.b));
  const m2 = await call("/api/portfolio/migrate-to-d1", env.ETI_EXECUTION_TOKEN, { environment: "internal_paper" }); assert.equal(m2.b.written, 0, "re-running copies nothing");
  const st = (await call("/api/portfolio/state?environment=internal_paper", env.ETI_EXECUTION_TOKEN)).b;
  assert.equal(st.storage, "d1"); assert.equal(st.positions.length, 1); assert.equal(st.positions[0].qty, 1); assert.match(st.sync.consistency, /strongly consistent/);
  const direct = await importKvToD1(kv as any, env.ETI_PORTFOLIO_DB, "internal_paper"); assert.equal(direct.written, 0);
});




test("[d1] agent KV migration batches bounded, parameterized, idempotent inserts", () => {
  const batch = buildInsertBatch([
    { key: "agent:a", value: "json-value", expires_at: null },
    { key: "agent:b", value: "value", expires_at: 123 },
  ]);
  assert.ok(batch);
  assert.ok(batch.sql.includes("ON CONFLICT(key) DO NOTHING"));
  assert.deepEqual(batch.params, ["agent:a", "json-value", "", "agent:b", "value", "123"]);
  assert.deepEqual(buildVerifyQuery([{ key: "agent:a" }, { key: "agent:b" }]).params, ["agent:a", "agent:b"]);
  assert.deepEqual(chunkRows([{ key: "a", value: "1" }, { key: "b", value: "2" }]).length, 1);
  assert.deepEqual(chunkMarketRows([{ category: "SPOT", rows_json: "[]" }, { category: "MARGIN", rows_json: "[]" }]).length, 1);
  assert.equal(chunkMarketRows(Array.from({ length: 16 }, (_, i) => ({ category: "C" + i, rows_json: "[]" }))).length, 2, "market inserts stay under D1's 100-variable limit");
  assert.deepEqual(queryResults({ success: true, result: [{ success: true, results: [{ count: 2 }] }] }), [{ count: 2 }]);
  assert.throws(() => queryResults({ success: false, errors: [{ message: "bad" }] }), /Cloudflare D1 query failed/);
});

test("[d1] expired portfolio KV values do not trigger read-time deletes and are pruned daily", async () => {
  const db = sqliteD1(), st = new PortfolioStore(db, "internal_paper");
  await st.kvPut("temporary", { value: 1 }, 60);
  await db.prepare("UPDATE pf_kv SET exp = 1 WHERE env = 'internal_paper' AND k = 'temporary'").run();
  db.queries.length = 0;
  assert.deepEqual(await st.kvGet("temporary", { fallback: true }), { fallback: true });
  assert.equal(db.queries.filter(sql => /^DELETE FROM pf_kv/.test(sql)).length, 0, "expired reads stay read-only");
  assert.equal(await st.pruneExpiredKv(2), 1);
  assert.equal(db.queries.filter(sql => /^DELETE FROM pf_kv/.test(sql)).length, 1, "scheduled maintenance performs one cleanup");
});

test("[d1] agent KV uses migrated schema and bounded keyset pagination without runtime DDL", async () => {
  const db = sqliteD1();
  await db.prepare("CREATE TABLE eti_kv (key TEXT PRIMARY KEY, value TEXT NOT NULL, expires_at INTEGER)").run();
  db.queries.length = 0;
  const kv = new D1KvAdapter(db);
  await kv.put("agent:a", "A");
  await kv.put("agent:b", "B");
  await kv.put("agent:c", "C");
  await kv.put("other:a", "X");
  const first = await kv.list({ prefix: "agent:", limit: 2 });
  assert.deepEqual(first.keys.map(x => x.name), ["agent:a", "agent:b"]);
  assert.equal(first.list_complete, false);
  const second = await kv.list({ prefix: "agent:", limit: 2, cursor: first.cursor });
  const listQueries = db.queries.slice();
  assert.deepEqual(second.keys.map(x => x.name), ["agent:c"]);
  assert.equal(second.list_complete, true);
  assert.equal(await kv.get("agent:a"), "A");
  await kv.put("agent:expired", "E", { expirationTtl: 1 });
  await db.prepare("UPDATE eti_kv SET expires_at = 1 WHERE key = 'agent:expired'").run();
  db.queries.length = 0;
  assert.equal(await kv.get("agent:expired"), null, "expired entries are absent on read");
  assert.equal(db.queries.filter(sql => /^DELETE FROM eti_kv/.test(sql)).length, 0, "reads never issue cleanup deletes");
  assert.equal(await kv.pruneExpired(2), 1, "daily maintenance removes expired rows");
  assert.equal(db.queries.filter(sql => /^DELETE FROM eti_kv/.test(sql)).length, 1);
  assert.ok(db.queries.every(sql => !/^CREATE TABLE/i.test(sql)), "request path must not issue DDL");
  assert.ok(listQueries.some(sql => sql.includes("key >= ? AND key < ?") && sql.includes("key > ?")), "list must use bounded keyset range");
});

import { readFileSync } from "node:fs";
test("[d1] migration file mirrors the runtime schema; provisioning helpers patch wrangler.jsonc and parse wrangler output", async () => {
  const mig = readFileSync(new URL("../migrations/0001_portfolio.sql", import.meta.url), "utf8");
  for (const s of SCHEMA) assert.ok(mig.includes(s), "migration lacks: " + s);
  const { patchWrangler, parseDatabaseId } = await import("../scripts/provision-d1.mjs");
  const live = readFileSync(new URL("../wrangler.jsonc", import.meta.url), "utf8");
  assert.match(live, /"binding": "ETI_PORTFOLIO_DB"/); assert.match(live, /"database_name": "eti-portfolio-db"/); assert.ok(!/"database_id"\s*:\s*"[^"]*"[^}]*"binding": "ETI_PORTFOLIO_DB"/.test(live), "no pinned id: wrangler provisions it on deploy");
  const cfg = live.replace(/,?\s*"d1_databases":\s*\[[\s\S]*?\]\s*,?/, ""), id = "123e4567-e89b-12d3-a456-426614174000";
  const patched = patchWrangler(cfg, "eti-portfolio-db", id); assert.ok(patched.includes('"ETI_PORTFOLIO_DB"') && patched.includes(id)); assert.equal(patchWrangler(patched, "eti-portfolio-db", id), patched, "idempotent");
  assert.doesNotThrow(() => JSON.parse(patched.replace(/^\s*\/\/.*$/gm, "")), "patched wrangler.jsonc is still valid JSON");
  assert.equal(parseDatabaseId('[[d1_databases]]\nbinding = "DB"\ndatabase_name = "x"\ndatabase_id = "' + id + '"'), id);
  assert.equal(parseDatabaseId('[[d1_databases]]\r\nbinding = "DB"\r\ndatabase_id = "' + id + '" # provisioned'), id);
  assert.equal(parseDatabaseId('{ "d1_databases": [ { "database_id": "' + id + '" } ] }'), id);
  assert.equal(parseDatabaseId('{ "result": { "uuid": "' + id + '" } }'), id);
  assert.throws(() => parseDatabaseId("nothing here"));
  const market = JSON.parse(patchWrangler(cfg, "sigmael-market-db", id));
  assert.equal(market.d1_databases.find((x: any) => x.binding === "ETI_MARKET_DB")?.migrations_dir, "migrations-market");
  const agent = JSON.parse(patchWrangler(cfg, "sigmael-agent-db", id));
  assert.equal(agent.d1_databases.find((x: any) => x.binding === "ETI_AGENT_DB")?.migrations_dir, "migrations-agent");
  assert.throws(() => patchWrangler(cfg, "sigmael-research-db", id), /Unknown D1 database/);
});
