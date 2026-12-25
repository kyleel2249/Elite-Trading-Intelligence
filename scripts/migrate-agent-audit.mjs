import { pathToFileURL } from "node:url";

const PAGE_SIZE = 100;
const BATCH_SIZE = 25;
const MARKER = "__sigmael_migration:agent-audit:v1";
const TABLES = [
  {
    table: "eti_agent_decisions",
    columns: ["id","created_at","symbol","interval","provider","action","confidence","executed","payload_json"],
    cursor: ["created_at","id"],
    order: "created_at, id",
  },
  {
    table: "eti_agent_outcomes",
    columns: ["event_id","decision_id","occurred_at","recorded_at","symbol","venue","status","order_id","quantity","average_fill_price","net_pnl","fees","funding","slippage_bps","payload_json"],
    cursor: ["occurred_at","event_id"],
    order: "occurred_at, event_id",
  },
];

export function queryResults(payload) {
  if (payload?.success !== true) throw new Error("Cloudflare D1 query failed: " + JSON.stringify(payload?.errors ?? []).slice(0, 1000));
  const result = payload.result?.[0];
  if (!result || result.success !== true || !Array.isArray(result.results)) throw new Error("Unexpected D1 query result");
  return result.results;
}
export function buildInsert(table, columns, row) {
  return {
    sql: "INSERT OR IGNORE INTO " + table + " (" + columns.join(", ") + ") VALUES (" + columns.map(() => "?").join(", ") + ")",
    params: columns.map((column) => row[column] ?? null),
  };
}
export function buildVerify(table, keyColumn, rows) {
  return {
    sql: "SELECT COUNT(*) AS count FROM " + table + " WHERE " + keyColumn + " IN (" + rows.map(() => "?").join(", ") + ")",
    params: rows.map((row) => row[keyColumn]),
  };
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
  const source = byName.get("eti-portfolio-db"), target = byName.get("sigmael-agent-db");
  if (!source?.uuid || !target?.uuid) throw new Error("Portfolio or agent D1 database is missing; run D1 provisioning first");
  const query = async (databaseId, sql, params = []) => queryResults(await request(
    "https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query",
    { method: "POST", body: JSON.stringify({ sql, params }) },
  ));
  const batch = async (databaseId, statements) => {
    const body = await request("https://api.cloudflare.com/client/v4/accounts/" + accountId + "/d1/database/" + databaseId + "/query",
      { method: "POST", body: JSON.stringify({ batch: statements }) });
    if (!Array.isArray(body.result) || body.result.length !== statements.length || body.result.some(x => x?.success !== true || !Array.isArray(x.results))) {
      throw new Error("Agent audit migration batch failed verification");
    }
    return body.result;
  };
  if ((await query(target.uuid, "SELECT value FROM eti_migration_state WHERE key = ?", [MARKER])).length) {
    console.log("Agent audit migration already verified; no copy is needed.");
    return;
  }

  const totals = {};
  for (const spec of TABLES) {
    const [keyColumn, tieColumn] = spec.cursor;
    let cursor = null, copied = 0, scanned = 0;
    for (;;) {
      const where = cursor
        ? " WHERE (" + keyColumn + " > ? OR (" + keyColumn + " = ? AND " + tieColumn + " > ?))"
        : "";
      const params = cursor ? [cursor[0], cursor[0], cursor[1]] : [];
      const rows = await query(source.uuid, "SELECT " + spec.columns.join(", ") + " FROM " + spec.table + where + " ORDER BY " + spec.order + " LIMIT " + PAGE_SIZE, params);
      if (!rows.length) break;
      scanned += rows.length;
      for (let i = 0; i < rows.length; i += BATCH_SIZE) {
        const chunk = rows.slice(i, i + BATCH_SIZE);
        const statements = chunk.map(row => buildInsert(spec.table, spec.columns, row));
        statements.push(buildVerify(spec.table, keyColumn, chunk));
        const results = await batch(target.uuid, statements);
        copied += results.slice(0, chunk.length).reduce((n, x) => n + Number(x.meta?.changes ?? 0), 0);
        if (Number(results[chunk.length]?.results?.[0]?.count ?? 0) !== chunk.length) {
          throw new Error("Agent audit migration verification failed for " + spec.table);
        }
      }
      const last = rows[rows.length - 1];
      cursor = [last[keyColumn], last[tieColumn]];
      if (rows.length < PAGE_SIZE) break;
    }
    const sourceCount = Number((await query(source.uuid, "SELECT COUNT(*) AS count FROM " + spec.table))[0]?.count ?? 0);
    const targetCount = Number((await query(target.uuid, "SELECT COUNT(*) AS count FROM " + spec.table))[0]?.count ?? 0);
    if (targetCount < sourceCount) throw new Error("Agent audit migration row-count verification failed for " + spec.table);
    totals[spec.table] = { scanned, copied, sourceCount, targetCount, verified: true };
  }
  const now = Date.now();
  await query(target.uuid,
    "INSERT INTO eti_migration_state (key, value, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at",
    [MARKER, String(now), String(now)]);
  console.log(JSON.stringify({ migration: "portfolio-agent-audit-to-agent-db", tables: totals, verified: true }));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  migrate().catch(error => { console.error(error instanceof Error ? error.message : "Agent audit migration failed"); process.exitCode = 1; });
}
