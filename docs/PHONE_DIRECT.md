# Phone-direct trading (Android)

Bitget refuses Cloudflare's addresses (HTTP 403), so the phone can trade on its own connection.

## Set up
1. In Bitget, create an API key with futures read and trade only. Leave withdrawal and transfer off.
2. Android app → Trade → **Phone-direct trading** → **Keys and limits**. Save, then check that **Test** says "Connected from this phone".
3. Set the per-order limit (default 100 USDT) and daily agent order limit (default 10). Gold needs a limit high enough to meet Bitget's minimum size.

## How it works
- Manual LIVE orders are signed on the phone and sent to Bitget. Keys are encrypted with Android Keystore and are never sent to the Worker.
- Agents (LIVE mode → Start auto-trade): the phone reads Bitget, sends market data, balances, positions and pending orders to `POST /api/agents/phone-plan`, and the Worker runs the same agent gates and returns sized order intents. The endpoint cannot place orders and stores nothing. The phone signs and sends.
- At most one position or order per contract and three in total. The phone limit only ever shrinks the agents' size.
- TPSL: the phone places a trailing order (0.5% callback, armed beyond breakeven and 0.35% costs) and never cancels a stop you set yourself.

## Limits
- Agents and new trailing stops need the phone on, online and the foreground service running. Android may stop it; turn off battery optimisation for the app. After a reboot, open the app.
- A losing position has no stop loss. Use **Stop agents and close all** to exit.
- Paper mode still runs on the server.

- On a Unified Trading Account the app uses `/api/v3` (`BitgetDirect`, `uta = true` by default).
