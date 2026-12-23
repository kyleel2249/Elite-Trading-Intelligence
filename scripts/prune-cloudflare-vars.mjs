/**
 * Keep the production Worker under the Workers Free limit of 64 variables + secrets.
 *
 * Removes only plaintext/JSON bindings that are (a) not referenced anywhere in worker/ or wrangler.jsonc, or
 * (b) with --code-managed, identical to the default in worker/config/defaults.ts (so removing them changes nothing).
 * Secrets, D1 and other resources, and dashboard values that differ from the default are always preserved.
 * Run --code-managed only after the Worker version that carries the defaults is deployed.
 */
import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { pathToFileURL } from "node:url";
import { DEFAULT_VARS } from "../worker/config/defaults.ts";

/** Variables once declared in wrangler.jsonc that hold a placeholder and are read by nothing on the Worker. */
const RETIRED = { DATABASE_URL: "postgresql+psycopg2://user:pass@host:5432/eti" };
/** Names that the Worker builds at runtime (for example CHAIN_RPC_BASE). */
const DYNAMIC_PREFIXES = ["CHAIN_RPC_"];

export function planPrune(bindings, source, { codeManaged = false, configVars = {} } = {}) {
  const referenced = (name) => name in configVars || DYNAMIC_PREFIXES.some((p) => name.startsWith(p))
    || new RegExp(`(?<![A-Z0-9_])${name}(?![A-Z0-9_])`).test(source);
  const redundant = (b) => b.type === "plain_text" && (
    (codeManaged && DEFAULT_VARS[b.name] === b.text) || (b.name in RETIRED && RETIRED[b.name] === b.text));
  const removed = bindings.filter((b) => ["plain_text", "json"].includes(b.type) && (redundant(b) || !referenced(b.name)));
  const kept = bindings.filter((b) => !removed.includes(b));
  const total = kept.filter((b) => ["plain_text", "json", "secret_text"].includes(b.type)).length;
  return { removed, kept, total };
}

async function workerSource(dir, out = []) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) await workerSource(path, out);
    else if (path.endsWith(".ts") && !path.endsWith(".test.ts")) out.push(await readFile(path, "utf8"));
  }
  return out;
}

async function main() {
  const token = process.env.CLOUDFLARE_API_TOKEN;
  const account = process.env.CLOUDFLARE_ACCOUNT_ID;
  const scriptName = process.env.CLOUDFLARE_WORKER_NAME || "sigmael-auto-trade";
  if (!token || !account) throw new Error("Cloudflare credentials are required for binding reconciliation.");
  const api = `https://api.cloudflare.com/client/v4/accounts/${account}/workers/scripts/${scriptName}/settings`;
  const headers = { authorization: `Bearer ${token}` };
  const response = await fetch(api, { headers });
  const current = await response.json();
  if (!response.ok || current.success !== true) throw new Error("Unable to read current Worker settings: " + JSON.stringify(current.errors ?? []));
  const bindings = Array.isArray(current.result?.bindings) ? current.result.bindings : [];
  const root = process.cwd();
  const configText = await readFile(join(root, "wrangler.jsonc"), "utf8");
  const config = JSON.parse(configText.replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, ""));
  const source = (await workerSource(join(root, "worker"))).join("\n");
  const codeManaged = process.argv.includes("--code-managed");
  const { removed, kept, total } = planPrune(bindings, source, { codeManaged, configVars: config.vars ?? {} });
  console.log(JSON.stringify({ worker: scriptName, codeManaged, before: bindings.length, variablesAndSecretsAfter: total, removed: removed.map((b) => b.name) }));
  if (total > 64) throw new Error(`Cloudflare Workers Free binding limit still exceeded: ${total}/64. No used binding or secret was removed.`);
  if (!removed.length) return console.log("No plaintext bindings need removal.");
  const form = new FormData();
  // "inherit" keeps each remaining binding, including secret values that the API never returns.
  form.set("settings", new Blob([JSON.stringify({ bindings: kept.map((b) => ({ type: "inherit", name: b.name })) })], { type: "application/json" }), "settings.json");
  const update = await fetch(api, { method: "PATCH", headers, body: form });
  const result = await update.json();
  if (!update.ok || result.success !== true) throw new Error("Cloudflare binding cleanup failed: " + JSON.stringify(result.errors ?? []));
  console.log("Cloudflare Worker binding cleanup completed.");
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) await main();
