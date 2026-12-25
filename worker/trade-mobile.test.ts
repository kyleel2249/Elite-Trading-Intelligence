import test from "node:test";
import assert from "node:assert/strict";
import { COMMAND_CSS, COMMAND_JS } from "./trade-desk/command-ui.ts";
import { NOTIFY_JS } from "./trade-desk/notifications-ui.ts";
import { TRADE_DESK_CSS } from "./trade-desk/ui.ts";
import { TRADING_TERMINAL_JS } from "./ui/trading-terminal.ts";

test("position cards expand, agent and summary cards use responsive grids", () => {
  new Function(COMMAND_JS);
  for (const text of ["Show details", "Hide details", "aria-expanded", "cc-agents"]) assert.ok(COMMAND_JS.includes(text), text);
  assert.match(COMMAND_CSS, /\.cc-agents\{[^}]*auto-fill,minmax\(min\(260px,100%\),1fr\)/);
  assert.match(COMMAND_CSS, /\.cc-sum\{[^}]*auto-fit/);
});

test("charts accept touch without trapping page scrolling", () => {
  assert.ok(COMMAND_JS.includes('addEventListener("pointerdown"'));
  assert.match(COMMAND_CSS, /touch-action:pan-y/);
  assert.equal(TRADING_TERMINAL_JS.includes("vertTouchDrag:true"), false);
  assert.equal(TRADING_TERMINAL_JS.split("(pointer: coarse)").length - 1, 2);
});

test("alerts open from the page header and stay visible on the command view", () => {
  new Function(NOTIFY_JS);
  assert.ok(NOTIFY_JS.includes('querySelector(".tt-head")'));
  assert.ok(NOTIFY_JS.includes('e.key==="Escape"'));
  assert.ok(COMMAND_JS.includes("window.sigAlerts.button()"));
  assert.match(COMMAND_CSS, /:not\(#command-centre\):not\(\.sig-alerts\)/);
});

test("the retired browser order panel exposes only a compact Android-app notice", () => {
  assert.match(TRADE_DESK_CSS, /\.td-retired\{/);
  assert.doesNotMatch(TRADE_DESK_CSS, /\.td\{/);
});
