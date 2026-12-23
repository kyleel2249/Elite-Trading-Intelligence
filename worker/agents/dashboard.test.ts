import test from "node:test";
import assert from "node:assert/strict";
import app from "../main.ts";
import { DASHBOARD_HTML } from "./dashboard.ts";
import { AGENT_ROSTER } from "./types.ts";

test("agents page shows every agent's responsibilities and both operating modes, with no LLM", () => {
  for (const a of AGENT_ROSTER) assert.ok(DASHBOARD_HTML.includes(`id='agent-${a.id}'`), a.id);
  assert.equal(DASHBOARD_HTML.split("<b>Responsibilities</b>").length - 1, AGENT_ROSTER.length);
  assert.equal(DASHBOARD_HTML.split("<span class='badge demo'>Demo</span>").length - 1, AGENT_ROSTER.length + 2);
  assert.equal(DASHBOARD_HTML.split("<span class='badge live'>Live</span>").length - 1, AGENT_ROSTER.length + 2);
  assert.doesNotMatch(DASHBOARD_HTML, /llm|anthropic|\[object Object\]/i);
});

test("the inline script parses and every element it looks up exists", () => {
  const script = DASHBOARD_HTML.split("<script>")[1].split("</script>")[0];
  new Function(script);
  for (const m of script.matchAll(/\$\('([A-Za-z_]+)'\)/g)) assert.ok(DASHBOARD_HTML.includes(`id='${m[1]}'`), "missing #" + m[1]);
});

test("removed LLM routes are gone", async () => {
  const res = await app.fetch(new Request("https://eti.test/api/agents/brief", { method: "POST" }), {} as any);
  assert.equal(res.status, 404);
  assert.equal((await app.fetch(new Request("https://eti.test/api/llm/usage"), {} as any)).status, 404);
});
