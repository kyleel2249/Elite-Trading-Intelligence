import { readFile, writeFile } from "node:fs/promises";\nimport { pathToFileURL } from "node:url";\n\nexport function patchWrangler(config, databaseName, databaseId) {\n  const parsed = JSON.parse(config);\n  const binding = databaseName === "eti-portfolio-db" ? "ETI_PORTFOLIO_DB" : ({ "sigmael-agent-db": "ETI_AGENT_DB", "sigmael-market-db": "ETI_MARKET_DB", "sigmael-execution-db": "ETI_EXECUTION_DB", "sigmael-research-db": "ETI_RESEARCH_DB", "sigmael-ops-db": "ETI_OPS_DB", "sigmael-finance-db": "ETI_FINANCE_DB", "sigmael-governance-db": "ETI_GOVERNANCE_DB" })[databaseName];\n  if (!binding) throw new Error("Unknown D1 database: " + databaseName);\n  parsed.d1_databases = parsed.d1_databases || [];\n  const entry = parsed.d1_databases.find(x => x.binding === binding);\n  if (entry) { entry.database_name = databaseName; entry.database_id = databaseId; }\n  else parsed.d1_databases.push({ binding, database_name: databaseName, database_id: databaseId });\n  return JSON.stringify(parsed, null, 2);\n}\n\nexport function parseDatabaseId(output) {\n  const json = output.match(/\\{[\\s\\S]*\\}/);\n  if (json) { try { const value = JSON.parse(json[0]); const id = value.database_id || value.result?.uuid || value.uuid; if (id) return id; } catch {} }\n  const match = output.match(/database_id\\s*=\\s*"([0-9a-f-]{36})"/i);\n  if (match) return match[1];\n  throw new Error("Could not parse D1 database ID");\n}\n

async function provision() {\nconst accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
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

const wanted = [
  ["ETI_AGENT_DB", "sigmael-agent-db"],
  ["ETI_MARKET_DB", "sigmael-market-db"],
  ["ETI_EXECUTION_DB", "sigmael-execution-db"],
  ["ETI_RESEARCH_DB", "sigmael-research-db"],
  ["ETI_OPS_DB", "sigmael-ops-db"],
  ["ETI_FINANCE_DB", "sigmael-finance-db"],
  ["ETI_GOVERNANCE_DB", "sigmael-governance-db"],
];
const existing = await api("/d1/database?per_page=100");
const byName = new Map(existing.map((db) => [db.name, db]));
const bindings = [];
for (const [binding, name] of wanted) {
  let db = byName.get(name);
  if (!db) {
    const created = await api("/d1/database", { method: "POST", body: JSON.stringify({ name }) });
    db = created;
    console.log(`Created D1 database ${name}`);
  } else console.log(`Reusing D1 database ${name}`);
  bindings.push({ binding, database_name: name, database_id: db.uuid, ...(binding === "ETI_MARKET_DB" ? { migrations_dir: "migrations-market" } : {}) });
}
const base = JSON.parse(await readFile("wrangler.jsonc", "utf8"));
base.d1_databases = [
  ...(base.d1_databases || []).filter((x) => !wanted.some(([binding]) => x.binding === binding)),
  ...bindings,
];
await writeFile("wrangler.generated.jsonc", JSON.stringify(base, null, 2) + "\n");
