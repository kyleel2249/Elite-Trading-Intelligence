# Python Global Alpha — retired execution path

The Python Global Alpha executor and position monitor are retired. The `/api/alpha/execute` and `/api/alpha/monitor` routes return HTTP 410 after recording an audit event. They cannot open, adjust, close or otherwise manage exchange positions.

Historical Alpha candidates, plans, predictions and audit records are retained for read-only reference. They are not active orders and do not confer trading authority.

Production order submission is restricted to the six assigned Gold, GBP and EUR agents through the Cloudflare Worker Bitget USDT-futures gateway. See [Agent assignments](AGENTS.md).
