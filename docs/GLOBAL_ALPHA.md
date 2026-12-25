# Global Alpha — retired

Global Alpha is not part of the active trading system. Its autonomous execution, scheduled trading, position monitoring and order-management routes are retired. Legacy execute and monitor requests return HTTP 410.

Historical research, strategy and trade records may remain available through read-only archive endpoints. They cannot create, modify or manage live positions. Legacy open positions must be reconciled and closed through the exchange's authorized account operations; Global Alpha has no remaining execution authority.

The active production roster is exactly six agents across Gold, GBP and EUR. See [Agent assignments](AGENTS.md) and [Execution authority](EXECUTION_AUTH.md).
