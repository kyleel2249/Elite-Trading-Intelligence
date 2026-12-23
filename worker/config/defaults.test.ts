import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { DEFAULT_VARS, withDefaultVars } from "./defaults.ts";

test("defaults never contain credentials", () => {
  assert.deepEqual(Object.keys(DEFAULT_VARS).filter(n => /(?:API_KEY|TOKEN|SECRET|PASSWORD|PASSPHRASE)/i.test(n)), []);
});
test("real bindings override defaults, and non-default bindings are preserved", () => {
  const db = {}, env = withDefaultVars({ ETI_KILL_SWITCH: "true", ETI_PORTFOLIO_DB: db }) as any;
  assert.equal(env.ETI_KILL_SWITCH, "true");
  assert.equal(env.ETI_PORTFOLIO_DB, db);
  assert.equal(env.APP_ENV, "production");
});
test("wrangler.jsonc declares no vars, so the Free plan binding limit is left to secrets", () => {
  const config = JSON.parse(readFileSync(new URL("../../wrangler.jsonc", import.meta.url), "utf8"));
  assert.equal(config.vars, undefined);
  assert.equal(config.keep_vars, true);
});
