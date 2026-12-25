import test from "node:test";
import assert from "node:assert/strict";
import app from "../main.ts";
import { DASHBOARD_HTML } from "./dashboard.ts";
import { AGENT_ROSTER } from "./types.ts";

test("read-only agents page lists exactly the six assigned portfolio traders", () => {
  assert.equal(AGENT_ROSTER.length, 6);
  for (const agent of AGENT_ROSTER) {
    assert.ok(DASHBOARD_HTML.includes(agent.id), agent.id);
    assert.ok(DASHBOARD_HTML.includes(agent.name), agent.name);
    assert.ok(DASHBOARD_HTML.includes(agent.mandate), agent.id);
    assert.ok(DASHBOARD_HTML.includes(agent.inputs[0]), agent.id);
  }
  assert.match(DASHBOARD_HTML, /XAUUSDT/);
  assert.match(DASHBOARD_HTML, /GBPUSDUSDT/);
  assert.match(DASHBOARD_HTML, /EURUSDUSDT/);
  assert.match(DASHBOARD_HTML, /LONG day trader/);
  assert.match(DASHBOARD_HTML, /SHORT scalper/);
  assert.match(DASHBOARD_HTML, /read-only roster/);
  assert.doesNotMatch(DASHBOARD_HTML, /oanda|order entry|executeDecision|api\/agents\/execute|llm|anthropic/i);
});

test("the browser dashboard no longer exposes order-entry controls or executable scripts", () => {
  assert.doesNotMatch(DASHBOARD_HTML, /<script|<button|<input|<form/i);
});

test("removed LLM routes are gone", async () => {
  const res = await app.fetch(new Request("https://eti.test/api/agents/brief", { method: "POST" }), {} as any);
  assert.equal(res.status, 404);
  assert.equal((await app.fetch(new Request("https://eti.test/api/llm/usage"), {} as any)).status, 404);
});
