import { readFile, writeFile } from "node:fs/promises";
import { pathToFileURL } from "node:url";

const WORKLOADS = [
  ["ETI_AGENT_DB", "sigmael-agent-db"],
  ["ETI_MARKET_DB", "sigmael-market-db"],
  ["ETI_EXECUTION_DB", "sigmael-execution-db"],
  ["ETI_RESEARCH_DB", "sigmael-research-db"],
  ["ETI_OPS_DB", "sigmael-ops-db"],
  ["ETI_FINANCE_DB", "sigmael-finance-db"],
  ["ETI_GOVERNANCE_DB", "sigmael-governance-db"],
];

export function patchWrangler(config, databaseName, databaseId) {
  const parsed = JSON.parse(config);
  const known = new Map(WORKLOADS.map(([binding, name]) => [name, binding]));
  known.set("eti-portfolio-db", "ETI_PORTFOLIO_DB");
  const binding = known.get(databaseName);
  if (!binding) throw new Error("Unknown D1 database: " + databaseName);
  parsed.d1_databases = parsed.d1_databases || [];
  const existing = parsed.d1_databases.find(x => x.binding === binding);
  if (existing) { existing.database_name = databaseName; existing.database_id = databaseId; }
  else parsed.d1_databases.push({ binding, database_name: databaseName, database_id: databaseId });
  if (binding === "ETI_MARKET_DB") {
    const market = parsed.d1_databases.find(x => x.binding === binding);
    market.migrations_dir = "migrations-market";
  }
  return JSON.stringify(parsed, null, 2);
}

export function parseDatabaseId(output) {
  const json = output.match(/\{[\s\S]*\}/);
  if (json) {
    try {
      const value = JSON.parse(json[0]);
      const id = value.database_id || value.result?.uuid || value.uuid;
      if (typeof id === "string" && /^[0-9a-f-]{36}$/i.test(id)) return id;
    } catch {}
  }
  // Wrangler may emit TOML, plain key/value diagnostics, or CRLF output.
  const match = output.match(/^\\s*database_id\\s*=\\s*["']?([0-9a-f-]{36})["']?\\s*$/im);
  if (match) return match[1].toLowerCase();
  throw new Error("Could not parse D1 database ID");
}

async function provision() {
  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
  const token = process.env.CLOUDFLARE_API_TOKEN;
  if (!accountId || !token) throw new Error("CLOUDFLARE_ACCOUNT_ID and CLOUDFLARE_API_TOKEN are required");
  const api = async (path, init = {}) => {
    const response = await fetch(`https://api.cloudflare.com/client/v4/accounts/${accountId}${path}`, {
      ...init, headers: { authorization: `Bearer ${token}`, "content-type": "application/json", ...(init.headers || {}) },
    });
    const body = await response.json().catch(() => ({}));
    if (!response.ok || body.success !== true) throw new Error(`Cloudflare D1 API ${response.status}: ${JSON.stringify(body.errors || body.messages || body).slice(0, 1200)}`);
    return body.result;
  };
  const existing = await api("/d1/database?per_page=100");
  const byName = new Map(existing.map(db => [db.name, db]));
  let config = await readFile("wrangler.jsonc", "utf8");
  for (const [binding, name] of WORKLOADS) {
    let db = byName.get(name);
    if (!db) {
      db = await api("/d1/database", { method: "POST", body: JSON.stringify({ name }) });
      console.log("Created D1 database " + name);
    } else console.log("Reusing D1 database " + name);
    config = patchWrangler(config, name, db.uuid);
  }
  await writeFile("wrangler.generated.jsonc", config + "\n");
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) await provision();
