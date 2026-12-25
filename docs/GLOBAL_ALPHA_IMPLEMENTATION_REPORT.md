# Global Alpha implementation report — historical archive

This document describes a previous Global Alpha implementation and is retained as historical engineering context. It does not describe the active production trading configuration.

Global Alpha autonomous execution has been retired. Its scheduled Worker loop is disabled, its legacy execution identity is rejected, and the Python AlphaExecutor cannot open new positions. Existing plans may only be monitored and closed.

Current production scope: exactly three portfolios (Gold, GBP and EUR), with one LONG day trader and one SHORT scalper per portfolio. See [Agent assignments](AGENTS.md).
