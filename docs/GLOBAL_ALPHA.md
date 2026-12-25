# Global Alpha — retired as an autonomous trader

Global Alpha research and historical records may remain available for reference, but its autonomous execution loop is retired. The Worker no longer schedules the Global Alpha trading cycle, and its legacy execution identity is rejected by the execution gateway. The Python AlphaExecutor also refuses new entries.

Existing legacy Alpha positions remain eligible for close-only monitoring and reconciliation. No Global Alpha actor may open new exposure.

The active trading roster is the six assigned Gold, GBP and EUR agents. See [Agent assignments](AGENTS.md), [Live execution](LIVE_TRADING.md) and [Bitget](BITGET.md).
