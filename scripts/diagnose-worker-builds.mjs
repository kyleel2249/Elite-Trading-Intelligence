const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
const tokens = [...new Set([process.env.CLOUDFLARE_BUILDS_API_TOKEN, process.env.CLOUDFLARE_API_TOKEN].filter(Boolean))];

async function api(path) {
  let lastError;
  for (const token of tokens) {
    const response = await fetch("https://api.cloudflare.com/client/v4/accounts/" + accountId + path, {
      headers: { authorization: "Bearer " + token, "content-type": "application/json" },
    });
    const body = await response.json().catch(() => ({}));
    if (response.ok && body.success === true) return body;
    const details = (body.errors || body.messages || []).map(x => typeof x === "string" ? x : x.message || JSON.stringify(x));
    lastError = new Error("Cloudflare Workers Builds API " + response.status + ": " + details.join("; "));
    // A stale/invalid dedicated diagnostics token must not prevent trying the active deployment token.
    if (response.status !== 401 && response.status !== 403) throw lastError;
  }
  throw lastError || new Error("Cloudflare Workers Builds API credentials are unavailable");
}

async function main() {
  if (!accountId || !tokens.length) throw new Error("Cloudflare account credentials are not available to this workflow");
  const scripts = await api("/workers/scripts?per_page=100");
  const worker = (scripts.result || []).find(x => x.id === "sigmael-auto-trade" || x.name === "sigmael-auto-trade");
  if (!worker?.tag) throw new Error("Could not resolve the sigmael-auto-trade Worker script tag");
  const builds = await api("/builds/workers/" + encodeURIComponent(worker.tag) + "/builds?per_page=20");
  const records = builds.result || [];
  console.log("::notice title=Workers Builds records::" + records.length + " returned; " + records.slice(0, 5).map(x => (x.build_outcome || x.status || "unknown") + " " + String(x.build_trigger_metadata?.commit_hash || "").slice(0, 8) + " [" + Object.keys(x).join(",").slice(0, 200) + "]").join(" | ").replace(/[\r\n%]+/g, " ").slice(0, 900));
  if (!records.length) {
    console.log("No Workers Builds records were returned for sigmael-auto-trade.");
    return;
  }
  const failed = records.find(x => String(x.build_outcome).startsWith("fail")) || records[0];
  console.log(JSON.stringify({
    worker: worker.id,
    selectedBuild: {
      build_uuid: failed.build_uuid,
      build_outcome: failed.build_outcome,
      created_on: failed.created_on,
      branch: failed.build_trigger_metadata?.branch,
      commit_hash: failed.build_trigger_metadata?.commit_hash,
      build_command: failed.build_trigger_metadata?.build_command,
      deploy_command: failed.build_trigger_metadata?.deploy_command,
    },
    recentBuilds: records.slice(0, 8).map(x => ({
      build_uuid: x.build_uuid, build_outcome: x.build_outcome, created_on: x.created_on,
      commit_hash: x.build_trigger_metadata?.commit_hash,
    })),
  }, null, 2));

  let cursor = "";
  const tail = [];
  for (let page = 0; page < 20; page++) {
    const suffix = "/builds/builds/" + encodeURIComponent(failed.build_uuid) + "/logs" + (cursor ? "?cursor=" + encodeURIComponent(cursor) : "");
    const response = await api(suffix);
    const lines = response.result?.lines || [];
    for (const entry of lines) {
      const timestamp = Array.isArray(entry) ? entry[0] : "";
      const message = Array.isArray(entry) ? entry[1] : entry;
      console.log((timestamp ? new Date(Number(timestamp) * 1000).toISOString() + " " : "") + String(message));
      tail.push(String(message));
    }
    cursor = response.result?.cursor || "";
    if (!cursor || !lines.length) break;
  }

  // Put the end of a failed build log on the run summary, so the cause is visible without opening the raw log.
  if (failed.build_outcome && String(failed.build_outcome).startsWith("fail")) {
    const text = tail.slice(-30).join("\n").replace(/[A-Za-z0-9_\-]{32,}/g, "[redacted]").slice(-3500);
    const escaped = text.replace(/%/g, "%25").replace(/\r/g, "%0D").replace(/\n/g, "%0A");
    console.log("::warning title=Workers Build " + failed.build_outcome + "::" + escaped);
  }
}

main().catch(error => {
  console.error(error instanceof Error ? error.message : "Unable to retrieve Cloudflare Worker build logs");
  console.error("Grant the diagnostics token the Cloudflare Workers Builds read/configuration permission and Workers Scripts read permission. The active CLOUDFLARE_API_TOKEN is tried as a fallback; deployment credentials are never modified.");
  console.log("::warning title=Workers Build log unavailable::" + String(error instanceof Error ? error.message : error).replace(/%/g, "%25").replace(/[\r\n]+/g, " ").slice(0, 600));
  // Diagnostics must not block the independent, already-verified Wrangler deployment.
  process.exitCode = 0;
});
