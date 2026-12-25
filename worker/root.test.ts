import { test } from "node:test";
import assert from "node:assert/strict";
import { bitgetConnection, _resetConnection } from "./root.ts";
import { withDefaultVars } from "./config/defaults.ts";
import { liveBlockers } from "./trade-desk/control.ts";

const creds = { BITGET_API_KEY: "k", BITGET_API_SECRET: "s", BITGET_API_PASSPHRASE: "p" };

test("live execution is open by default once the secrets exist, and can still be closed", () => {
  assert.deepEqual(liveBlockers(withDefaultVars({ ...creds })), []);
  assert.equal(liveBlockers(withDefaultVars({ ...creds, ETI_BITGET_LIVE_ENABLED: "false" })).length, 1);
});

test("the connection report names a futures failure and ignores a spot-only one", async () => {
  const real = globalThis.fetch;
  try {
    let blocked = "/api/v2/mix/account/accounts";
    globalThis.fetch = (async (url: any) => String(url).includes(blocked) ? new Response("<html>", { status: 403 }) : new Response('{"code":"00000","data":[]}')) as typeof fetch;
    _resetConnection();
    assert.match((await bitgetConnection(creds)).problem!, /geo_or_ip_blocked/);
    blocked = "/api/v2/spot/account/assets";
    _resetConnection();
    assert.equal((await bitgetConnection(creds)).ok, true);
  } finally { globalThis.fetch = real; _resetConnection(); }
});
