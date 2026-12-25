const accountId = process.env.CLOUDFLARE_ACCOUNT_ID;
const token = process.env.CLOUDFLARE_BUILDS_API_TOKEN || process.env.CLOUDFLARE_API_TOKEN;

async function api(path) {
  const response = await fetch("https://api.cloudflare.com/client/v4/accounts/" + accountId + path, {
    headers: { authorization: "Bearer " + token, "content-type": "application/json" },
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok || body.success !== true) {
    const details = (body.errors || body.messages || []).map(x => typeof x === "string" ? x : x.message || JSON.stringify(x));
    throw new Error("Cloudflare Workers Builds API " + response.status + ": " + details.join("; "));
  }
  return body;
}

async function main() {
  if (!accountId || !token) throw new Error("Cloudflare account credentials are not available to this workflow");
  const scripts = await api("/workers/scripts?per_page=100");
  const worker = (scripts.result || []).find(x => x.id === "sigmael-auto-trade" || x.name === "sigmael-auto-trade");
  if (!worker?.tag) throw new Error("Could not resolve the sigmael-auto-trade Worker script tag");
  const builds = await api("/builds/workers/" + encodeURIComponent(worker.tag) + "/builds?per_page=20");
  const records = builds.result || [];
  if (!records.length) {
    console.log("No Workers Builds records were returned for sigmael-auto-trade.");
    return;
  }
  const failed = records.find(x => x.build_outcome === "failure") || records[0];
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
  for (let page = 0; page < 20; page++) {
    const suffix = "/builds/builds/" + encodeURIComponent(failed.build_uuid) + "/logs" + (cursor ? "?cursor=" + encodeURIComponent(cursor) : "");
    const response = await api(suffix);
    const lines = response.result?.lines || [];
    for (const entry of lines) {
      const timestamp = Array.isArray(entry) ? entry[0] : "";
      const message = Array.isArray(entry) ? entry[1] : entry;
      console.log((timestamp ? new Date(Number(timestamp) * 1000).toISOString() + " " : "") + String(message));
    }
    cursor = response.result?.cursor || "";
    if (!cursor || !lines.length) break;
  }
}

main().catch(error => {
  console.error(error instanceof Error ? error.message : "Unable to retrieve Cloudflare Worker build logs");
  console.error("Set CLOUDFLARE_BUILDS_API_TOKEN to a user-owned Cloudflare token with Account: Workers CI Read and Workers Scripts Read. Keep CLOUDFLARE_API_TOKEN unchanged for deployments.");
  // Diagnostics must not block the independent, already-verified Wrangler deployment.
  process.exitCode = 0;
});
