import test from "node:test";
import assert from "node:assert/strict";
import { planPrune } from "../../scripts/prune-cloudflare-vars.mjs";

const b = (name: string, text?: string, type = "plain_text") => ({ name, text, type });

test("removes only unreferenced or default-identical plaintext bindings", () => {
  const bindings = [b("APP_ENV", "production"), b("ETI_KILL_SWITCH", "true"), b("CHAIN_RPC_BASE", "https://rpc"), b("OLD_UNUSED", "1"), b("BYBIT_API_KEY", undefined, "secret_text"), { name: "ETI_PORTFOLIO_DB", type: "d1" }];
  const source = "env.APP_ENV env.ETI_KILL_SWITCH";
  assert.deepEqual(planPrune(bindings, source).removed.map((x: any) => x.name), ["OLD_UNUSED"]);
  const after = planPrune(bindings, source, { codeManaged: true });
  assert.deepEqual(after.removed.map((x: any) => x.name), ["APP_ENV", "OLD_UNUSED"]);
  assert.equal(after.total, 3, "kill-switch override, RPC URL and secret are preserved");
});
