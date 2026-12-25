import { readFile, writeFile } from "node:fs/promises";
import { pathToFileURL } from "node:url";

// Only provision databases with an active, tested workload. Reserved empty databases
// add cost/operational surface without reducing account-level D1 quotas.
const WORKLOADS = [
  ["ETI_AGENT_DB", "sigmael-agent-db"],
  ["ETI_MARKET_DB", "sigmael-market-db"],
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
  if (binding === "ETI_AGENT_DB") {
    const agent = parsed.d1_databases.find(x => x.binding === binding);
    agent.migrations_dir = "migrations-agent";
  }
  return JSON.stringify(parsed, null, 2);
}

export function parseDatabaseId(output) {
  const text = String(output ?? "").trim();
  // Wrangler/API JSON can wrap the UUID at the top level or under result.
  try {
    const value = JSON.parse(text);
    const candidates = [value?.database_id, value?.uuid, value?.result?.uuid, value?.result?.database_id, ...(Array.isArray(value?.d1_databases) ? value.d1_databases.map(db => db?.database_id) : [])];
    const id = candidates.find(v => typeof v === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(v));
    if (id) return id.toLowerCase();
  } catch {}
  // Parse one TOML assignment per line. Avoid multiline \s matching across
  // unrelated configuration fields, and tolerate CRLF, log prefixes and comments.
  for (const line of text.split(/\r?\n/)) {
    const match = line.match(/(?:^|\s)database_id\s*=\s*["']?([0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})["']?\s*(?:#.*)?$/i);
    if (match) return match[1].toLowerCase();
  }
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
