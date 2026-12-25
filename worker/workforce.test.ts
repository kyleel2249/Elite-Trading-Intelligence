import test from "node:test";
import assert from "node:assert/strict";
import { workforce } from "./trade-desk/workforce.ts";
import { AGENT_ROSTER } from "./agents/types.ts";
import { COMMAND_JS } from "./trade-desk/command-ui.ts";

test("workforce exposes only the six assigned portfolio traders", async () => {
  const { agents, warnings } = await workforce({}, "live", null, []);
  assert.equal(agents.length, 6);
  assert.deepEqual(new Set(agents.map((a) => a.id)), new Set(AGENT_ROSTER.map((a) => a.id)));
  assert.ok(agents.every((a) => a.trades && a.status === "Idle"));
  assert.equal(agents.filter((a) => a.category === "Scalping").length, 3);
  assert.equal(agents.filter((a) => a.category === "Day trading").length, 3);
  assert.ok(agents.every((a) => a.instruments.length === 1));
  assert.ok(agents.every((a) => a.execution !== "Advises only; does not place orders"));
  assert.deepEqual(warnings, []);
  new Function(COMMAND_JS);
});
