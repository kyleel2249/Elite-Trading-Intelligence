import { pathToFileURL } from "node:url";

const PAGE_SIZE = 500;
const BATCH_SIZE = 25;
const MAX_BATCH_CHARS = 200_000;
const MARKER = "portfolio-catalogue-to-market-v1";

export function chunkRows(rows) {
  const chunks = [];
  let current = [], size = 0;
  for (const row of rows) {
    const rowSize = Object.values(row).reduce((n, value) => n + String(value ?? "").length, 0);
    if (current.length && (current.length >= BATCH_SIZE || size + rowSize > MAX_BATCH_CHARS)) {
      chunks.push(current); current = []; size = 0;
    }
    current.push(row); size += rowSize;
  }
  if (current.length) chunks.push(current);
  return chunks;
}

async function migrate() {
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
  const token = process.env.CLOUDFLARE_API_TOKEN;
  if (!accountId || !token) throw new Error("CLOUDFLARE_ACCOUNT_ID and CLOUDFLARE_API_TOKEN are required");

  const request = async (url, init = {}) => {
    const response = await fetch(url, {
      ...init,
      headers: { authorization: "Bearer " + token, "content-type": "application/json", ...(init.headers || {}) },
    });
    const body = await response.json().catch(() => ({}));
    if (!response.ok || body.success !== true) throw new Error("Cloudflare D1 API " + response.status + ": " + JSON.stringify(body.errors ?? body.messages ?? body).slice(0, 1200));
    return body;
  };

  const databases = [];
  for (let page = 1; page <= 20; page++) {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database?page=" + page + "&per_page=100");
    databases.push(...(Array.isArray(body.result) ? body.result : []));
    if (page >= Number(body.result_info?.total_pages ?? 1)) break;
  }
  const byName = new Map(databases.map(db => [db.name, db]));
  const source = byName.get("eti-portfolio-db");
  const target = byName.get("sigmael-market-db");
  if (!source?.uuid || !target?.uuid) throw new Error("Portfolio or market D1 database is missing; run D1 provisioning first");

  const query = async (databaseId, sql, params = []) => {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query", {
      method: "POST", body: JSON.stringify({ sql, params }),
    });
    const result = body.result?.[0];
    if (!result || result.success !== true || !Array.isArray(result.results)) throw new Error("Cloudflare D1 query returned an unexpected result shape");
    return result.results;
  };
  const batch = async (databaseId, statements) => {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query", {
      method: "POST", body: JSON.stringify({ batch: statements }),
    });
    if (!Array.isArray(body.result) || body.result.length !== statements.length || body.result.some(r => r?.success !== true || !Array.isArray(r.results))) {
      throw new Error("Cloudflare D1 migration batch returned an unexpected result shape");
    }
    return body.result;
  };

  const marker = await query(target.uuid, "SELECT value FROM eti_market_migration_state WHERE key = ?", [MARKER]);
  if (marker.length) {
    console.log("Market catalogue migration already verified; no D1 copy is needed.");
    return;
  }

  let copied = { snapshots: 0, events: 0, metadata: 0 };
  const snapshots = await query(source.uuid, "SELECT category, rows_json, pair_count, content_hash, fetched_at, changed_at FROM eti_bitget_catalogue ORDER BY category");
  for (const rows of chunkRows(snapshots)) {
    const params = rows.flatMap(r => [String(r.category), String(r.rows_json), String(r.pair_count), String(r.content_hash), String(r.fetched_at), String(r.changed_at)]);
    const insert = { sql: "INSERT INTO eti_bitget_catalogue (category, rows_json, pair_count, content_hash, fetched_at, changed_at) VALUES " + rows.map(() => "(?, ?, ?, ?, ?, ?)").join(", ") + " ON CONFLICT(category) DO NOTHING", params };
    const verify = { sql: "SELECT COUNT(*) AS count FROM eti_bitget_catalogue WHERE category IN (" + rows.map(() => "?").join(", ") + ")", params: rows.map(r => String(r.category)) };
    const result = await batch(target.uuid, [insert, verify]);
    copied.snapshots += Number(result[0]?.meta?.changes ?? 0);
    if (Number(result[1]?.results?.[0]?.count ?? 0) !== rows.length) throw new Error("Market catalogue snapshot migration verification failed");
  }

  let cursor = 0;
  for (;;) {
    const rows = await query(source.uuid, "SELECT id, at, category, change, symbol FROM eti_bitget_catalogue_events WHERE id > ? ORDER BY id LIMIT " + PAGE_SIZE, [String(cursor)]);
    if (!rows.length) break;
    for (const group of chunkRows(rows)) {
      const params = group.flatMap(r => [String(r.id), String(r.at), String(r.category), String(r.change), String(r.symbol)]);
      const insert = { sql: "INSERT INTO eti_bitget_catalogue_events (legacy_id, at, category, change, symbol) VALUES " + group.map(() => "(?, ?, ?, ?, ?)").join(", ") + " ON CONFLICT(legacy_id) DO NOTHING", params };
      const verify = { sql: "SELECT COUNT(*) AS count FROM eti_bitget_catalogue_events WHERE legacy_id IN (" + group.map(() => "?").join(", ") + ")", params: group.map(r => String(r.id)) };
      const result = await batch(target.uuid, [insert, verify]);
      copied.events += Number(result[0]?.meta?.changes ?? 0);
      if (Number(result[1]?.results?.[0]?.count ?? 0) !== group.length) throw new Error("Market catalogue event migration verification failed");
    }
    cursor = Number(rows[rows.length - 1].id);
    if (rows.length < PAGE_SIZE) break;
  }

  const metadata = await query(source.uuid, "SELECT k, v, updated_at FROM eti_bitget_catalogue_meta ORDER BY k");
  for (const rows of chunkRows(metadata)) {
    const params = rows.flatMap(r => [String(r.k), String(r.v), String(r.updated_at)]);
    const insert = { sql: "INSERT INTO eti_bitget_catalogue_meta (k, v, updated_at) VALUES " + rows.map(() => "(?, ?, ?)").join(", ") + " ON CONFLICT(k) DO NOTHING", params };
    const verify = { sql: "SELECT COUNT(*) AS count FROM eti_bitget_catalogue_meta WHERE k IN (" + rows.map(() => "?").join(", ") + ")", params: rows.map(r => String(r.k)) };
    const result = await batch(target.uuid, [insert, verify]);
    copied.metadata += Number(result[0]?.meta?.changes ?? 0);
    if (Number(result[1]?.results?.[0]?.count ?? 0) !== rows.length) throw new Error("Market catalogue metadata migration verification failed");
  }

  const counts = {};
  for (const table of ["eti_bitget_catalogue", "eti_bitget_catalogue_events", "eti_bitget_catalogue_meta"]) {
    const sourceCount = await query(source.uuid, "SELECT COUNT(*) AS count FROM " + table);
    const targetCount = await query(target.uuid, "SELECT COUNT(*) AS count FROM " + table);
    counts[table] = { source: Number(sourceCount[0]?.count ?? 0), target: Number(targetCount[0]?.count ?? 0) };
    if (counts[table].target < counts[table].source) throw new Error("Market catalogue migration count verification failed for " + table);
  }

  const now = Date.now();
  await query(target.uuid, "INSERT INTO eti_market_migration_state (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at", [MARKER, String(now), String(now)]);
  console.log(JSON.stringify({ migration: MARKER, copied, counts, verified: true }));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  migrate().catch(error => { console.error(error instanceof Error ? error.message : "Market catalogue migration failed"); process.exitCode = 1; });
}
