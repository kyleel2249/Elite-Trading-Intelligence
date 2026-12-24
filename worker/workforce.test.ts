import test from "node:test";
import assert from "node:assert/strict";
import { workforce } from "./trade-desk/workforce.ts";
import { AGENT_ROSTER } from "./agents/types.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";

test("every agent stays listed when idle, and unrecorded results are never zero", async () => {
  const { agents } = await workforce({}, "demo", null, []);
  assert.equal(agents.length, AGENT_ROSTER.length + 4);
  assert.ok(agents.every((a) => a.status === "Idle"));
  assert.equal(agents.find((a) => a.id === "quant")!.realized, null);
  assert.ok(agents.some((a) => a.category === "Scalping") && agents.some((a) => a.category === "Day trading"));
  new Function(COMMAND_JS);
});
