import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";

const read = (path: string) => readFileSync(new URL(path, import.meta.url), "utf8");

test("runtime remains LLM-free: no hosted model SDKs or inference endpoints", () => {
  const packageJson = JSON.parse(read("../../package.json"));
  const requirements = read("../../requirements.txt").toLowerCase();
  const dependencies = Object.keys({
    ...(packageJson.dependencies ?? {}),
    ...(packageJson.devDependencies ?? {}),
  }).map((name) => name.toLowerCase());
  const forbiddenPackages = /^(openai|@anthropic-ai\/sdk|anthropic|@google\/generative-ai|google-generativeai|litellm|langchain|langchain-openai)$/;
  assert.deepEqual(dependencies.filter((name) => forbiddenPackages.test(name)), []);
  for (const line of requirements.split(/\r?\n/)) {
    const name = line.trim().split(/[<=>~!]/, 1)[0].split("[", 1)[0];
    assert.equal(forbiddenPackages.test(name), false, "Python requirements must not add an LLM client");
  }

  const runtimeFiles = [
    "../../worker/agents",
    "../../worker/analysis",
  ];
  const sources = runtimeFiles.map((path) => {
    const visit = (dir: string): string[] => readdirSync(new URL(dir, import.meta.url), { withFileTypes: true })
      .flatMap((entry: any) => entry.isDirectory()
        ? visit(dir + "/" + entry.name)
        : /\.(ts|tsx)$/.test(entry.name) && !entry.name.endsWith(".test.ts") ? [readFileSync(new URL(dir + "/" + entry.name, import.meta.url), "utf8")] : []);
    return visit(path).join("\n");
  }).join("\n");
  assert.doesNotMatch(sources, /https?:\/\/(api\.openai\.com|api\.anthropic\.com|generativelanguage\.googleapis\.com)\b/i);
  assert.doesNotMatch(sources, /from\s+["'](?:openai|@anthropic-ai\/sdk|@google\/generative-ai)["']/i);
});

test("agent automation uses gated Bitget futures live execution with internal-paper fallback", () => {
  const autopilot = read("./autopilot.ts");
  const runtime = read("./health.ts");
  assert.match(autopilot, /ETI_AGENT_AUTOPILOT_EXECUTION_MODE/);
  assert.match(autopilot, /demoRequested\s*\?\s*"bitget_demo"\s*:\s*liveRequested\s*\?\s*"bitget_live"\s*:\s*"internal_paper_only"/);
  assert.match(autopilot, /broker:\s*demoMode\s*\?\s*"bitget_demo"\s*:\s*"bitget"/);
  assert.match(autopilot, /broker:\s*"eti_paper"/);
  assert.match(autopilot, /liveOrdersAllowed:\s*ready/);
  assert.match(autopilot, /getOpenOrders/);
  assert.match(autopilot, /getPositions/);
  assert.doesNotMatch(autopilot, /existing_live_position_missing_protective_stop/);
  assert.match(autopilot, /live_order_already_open/);
  const executableAutopilot = autopilot.replace(/\/\*[\s\S]*?\*\/|\/\/[^\n]*/g, "");
  assert.doesNotMatch(executableAutopilot, /\/api\/orders\/live/);
  assert.match(runtime, /autopilotLiveRequested/);
  assert.match(runtime, /mode: autopilotDemoRequested \? "bitget_demo" : autopilotLiveRequested \? "bitget_live" : "internal_paper_only"/);
  assert.match(runtime, /liveOrdersAllowed: autopilotDemoRequested \? bitgetDemoReady : autopilotLiveReady/);
  assert.match(runtime, /agentCouncilExecutionIntegrated: true/);
  assert.match(runtime, /bitgetServerSideScheduledAnalysis: true/);
});
