import { pathToFileURL } from "node:url";

const PAGE_SIZE = 500;
const INSERT_BATCH_SIZE = 25;
const MAX_BATCH_CHARS = 200_000;
const MIGRATION_MARKER = "__sigmael_migration:agent-kv:v1";

export function queryResults(payload) {
  if (payload?.success !== true) throw new Error("Cloudflare D1 query failed: " + JSON.stringify(payload?.errors ?? []).slice(0, 1000));
  const result = payload.result?.[0];
  if (!result || result.success !== true || !Array.isArray(result.results)) throw new Error("Cloudflare D1 query returned an unexpected result shape");
  return result.results;
}

export function buildInsertBatch(rows) {
  if (!Array.isArray(rows) || rows.length === 0) return null;
  const values = rows.map(() => "(?, ?, NULLIF(?, ''))").join(", ");
  const params = [];
  for (const row of rows) {
    params.push(String(row.key), String(row.value), row.expires_at == null ? "" : String(row.expires_at));
  }
  return {
    sql: "INSERT INTO eti_kv (key, value, expires_at) VALUES " + values + " ON CONFLICT(key) DO NOTHING",
    params,
  };
}

export function chunkRows(rows) {
  const chunks = [];
  let current = [], chars = 0;
  for (const row of rows) {
    const size = String(row.key).length + String(row.value).length + String(row.expires_at ?? "").length;
    if (current.length && (current.length >= INSERT_BATCH_SIZE || chars + size > MAX_BATCH_CHARS)) {
      chunks.push(current); current = []; chars = 0;
    }
    current.push(row); chars += size;
  }
  if (current.length) chunks.push(current);
  return chunks;
}

export function buildVerifyQuery(rows) {
  const keys = rows.map(row => String(row.key));
  return { sql: "SELECT COUNT(*) AS count FROM eti_kv WHERE key IN (" + keys.map(() => "?").join(", ") + ")", params: keys };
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
  const target = byName.get("sigmael-agent-db");
  if (!source?.uuid || !target?.uuid) throw new Error("Portfolio or agent D1 database is missing; run D1 provisioning first");

  const query = async (databaseId, sql, params = []) => {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query", {
      method: "POST",
      body: JSON.stringify({ sql, params }),
    });
    return queryResults(body);
  };

  const queryBatch = async (databaseId, queries) => {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query", {
      method: "POST",
      body: JSON.stringify({ batch: queries }),
    });
    if (!Array.isArray(body.result) || body.result.length !== queries.length || body.result.some(item => item?.success !== true || !Array.isArray(item.results))) {
      throw new Error("Cloudflare D1 batch returned an unexpected result shape");
    }
    return body.result;
  };

  const marker = await query(target.uuid, "SELECT value FROM eti_migration_state WHERE key = ?", [MIGRATION_MARKER]);
  if (marker.length) {
    console.log("Agent KV migration already verified; no D1 copy is needed.");
    return;
  }

  const now = Date.now();
  let cursor = "";
  let copied = 0;
  for (;;) {
    const rows = await query(source.uuid,
      "SELECT key, value, expires_at FROM eti_kv WHERE key > ? AND (expires_at IS NULL OR expires_at > ?) ORDER BY key LIMIT " + PAGE_SIZE,
      [cursor, String(now)]);
    if (!rows.length) break;

    for (const chunk of chunkRows(rows)) {
      const insert = buildInsertBatch(chunk);
      if (!insert) continue;
      const results = await queryBatch(target.uuid, [insert, buildVerifyQuery(chunk)]);
      copied += Number(results[0]?.meta?.changes ?? 0);
      if (Number(results[1]?.results?.[0]?.count ?? 0) !== chunk.length) throw new Error("Agent KV migration verification failed for a copied key batch");
    }
    cursor = String(rows[rows.length - 1].key);
    if (rows.length < PAGE_SIZE) break;
  }

  // A retry is safe: existing target keys are never overwritten. Verify that all
  // active source rows are present in the destination after the idempotent copy.
  const sourceCount = await query(source.uuid,
    "SELECT COUNT(*) AS count FROM eti_kv WHERE expires_at IS NULL OR expires_at > ?",
    [String(now)]);
  const targetCount = await query(target.uuid,
    "SELECT COUNT(*) AS count FROM eti_kv WHERE expires_at IS NULL OR expires_at > ?",
    [String(now)]);
  const required = Number(sourceCount[0]?.count ?? 0);
  const available = Number(targetCount[0]?.count ?? 0);
  if (available < required) throw new Error("Agent KV migration verification failed: destination active row count is below source count");
  await query(target.uuid,
    "INSERT INTO eti_migration_state (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
    [MIGRATION_MARKER, String(now), String(now)]);
  console.log(JSON.stringify({ migration: "agent-kv-to-d1", copied, sourceActiveRows: required, destinationActiveRows: available, verified: true }));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  migrate().catch(error => { console.error(error instanceof Error ? error.message : "Agent KV migration failed"); process.exitCode = 1; });
}
