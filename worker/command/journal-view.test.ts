import test from "node:test";
import assert from "node:assert/strict";
import vm from "node:vm";
import { commandPageComplete } from "./compose.ts";

const html = commandPageComplete();
const script = (html.match(/<script>([\\s\\S]*)<\\/script>/) || [])[1] || "";

test("command centre page script is valid JavaScript", () => {
  assert.doesNotThrow(() => new vm.Script(script));
});

test("command centre does not render execution journal or performance analytics inline", () => {
  assert.doesNotMatch(html, /data-view="journal"|data-view="analytics"|Journal summary|Performance analytics|Order outcomes/);
  assert.doesNotMatch(script, /api\\/journal\\/(summary|trades|stats|insights)/);
});

test("command centre keeps the remaining command and portfolio surfaces intact", () => {
  assert.match(html, /Trading/);
  assert.match(html, /Portfolio/);
});