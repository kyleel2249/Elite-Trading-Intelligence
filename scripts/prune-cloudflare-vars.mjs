import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";

const token = process.env.CLOUDFLARE_API_TOKEN;
const account = process.env.CLOUDFLARE_ACCOUNT_ID;
const scriptName = process.env.CLOUDFLARE_WORKER_NAME || "sigmael-auto-trade";
if (!token || !account) throw new Error("Cloudflare credentials are required for binding reconciliation.");
const root = process.cwd();
const api = `https://api.cloudflare.com/client/v4/accounts/${account}/workers/scripts/${scriptName}/settings`;
const headers = { authorization: `Bearer ${token}` };
const response = await fetch(api, { headers });
const current = await response.json();
if (!response.ok || current.success !== true) throw new Error("Unable to read current Worker settings: " + JSON.stringify(current.errors ?? []));
const bindings = Array.isArray(current.result?.bindings) ? current.result.bindings : [];
const files = [];
async function walk(dir) {
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) await walk(path);
    else if (entry.isFile() && path.endsWith(".ts")) files.push(path);
  }
}
await walk(join(root, "worker"));
const used = new Set();
const patterns = [
  /\benv\s*(?:\?\.|\.)\s*([A-Z][A-Z0-9_]*)/g,
  /\benv\s*\[\s*["']([A-Z][A-Z0-9_]*)["']\s*\]/g,
  /\bprocess\.env\.([A-Z][A-Z0-9_]*)/g,
];
for (const path of files) {
  const source = await readFile(path, "utf8");
  for (const pattern of patterns) for (const match of source.matchAll(pattern)) used.add(match[1]);
}
const configText = await readFile(join(root, "wrangler.jsonc"), "utf8");
const config = JSON.parse(configText.replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|\s)\/\/.*$/gm, ""));
for (const name of Object.keys(config.vars ?? {})) used.add(name);
const removed = bindings.filter(b => ["plain_text", "json"].includes(b.type) && !used.has(b.name));
const kept = bindings.filter(b => !removed.includes(b));
const total = kept.filter(b => ["plain_text", "json", "secret_text"].includes(b.type)).length;
console.log(JSON.stringify({ worker: scriptName, before: bindings.length, after: total, removedUnusedPlaintextBindings: removed.map(b => b.name), preservedSecrets: kept.filter(b => b.type === "secret_text").length }));
if (total > 64) throw new Error(`Cloudflare Workers Free binding limit still exceeded after safe pruning: ${total}/64. No used binding or secret was removed.`);
if (!removed.length) {
  console.log("No unused plaintext bindings require pruning.");
  process.exit(0);
}
const form = new FormData();
form.set("settings", new Blob([JSON.stringify({ bindings: kept })], { type: "application/json" }), "settings.json");
const update = await fetch(api, { method: "PATCH", headers, body: form });
const result = await update.json();
if (!update.ok || result.success !== true) throw new Error("Cloudflare binding cleanup failed: " + JSON.stringify(result.errors ?? []));
console.log("Cloudflare Worker binding cleanup completed; secrets and code-referenced variables were preserved.");
