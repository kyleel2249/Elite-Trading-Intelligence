import test from "node:test";
import assert from "node:assert/strict";
import vm from "node:vm";
import { commandPageComplete } from "./compose.ts";

const html = commandPageComplete();
const scriptStart = html.indexOf("<script>");
const scriptEnd = html.indexOf("</script>", scriptStart);
const script = scriptStart >= 0 && scriptEnd >= 0 ? html.slice(scriptStart + 8, scriptEnd) : "";

test("command centre page script is valid JavaScript", () => { assert.doesNotThrow(() => new vm.Script(script)); });
test("command centre does not render execution journal or performance analytics inline", () => {
  assert.doesNotMatch(html, /data-view="journal"|data-view="analytics"|Journal summary|Performance analytics|Order outcomes/);
  for (const path of ["/api/journal/summary", "/api/journal/trades", "/api/journal/stats", "/api/journal/insights"]) assert.equal(script.includes(path), false);
});
test("command centre keeps the remaining command and portfolio surfaces intact", () => {
  assert.match(html, /Trading/); assert.match(html, /Portfolio/);
});