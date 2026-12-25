# Legacy futures paper simulation

This Python futures-paper API is a manual simulation tool, not an autonomous trading agent. New simulated positions are restricted to the three active portfolio contracts: `XAUUSDT`, `GBPUSDUSDT` and `EURUSDUSDT`. The API does not create or schedule trading agents.

The active autonomous scalpers require live Bitget futures; this long/short paper simulator is not used by the six-agent autopilot. Existing off-scope paper positions may be closed but cannot receive new exposure.

The routes remain API-key protected:

- `POST /api/futures-paper/accounts`
- `GET /api/futures-paper/accounts/{id}`
- `POST /api/futures-paper/accounts/{id}/orders`
- `POST /api/futures-paper/accounts/{id}/positions/{symbol}/close`
- `POST /api/futures-paper/accounts/{id}/mark`
- `GET /api/futures-paper/accounts/{id}/positions`
- `GET /api/futures-paper/accounts/{id}/events`

Simulation results are not exchange fills and do not affect live Bitget positions.
