# Python Global Alpha — retired execution path

The Python Global Alpha execution path is retired. `AlphaExecutor.execute()` now rejects new entries with `legacy_alpha_executor_retired`. Its position monitor remains only to manage and close pre-existing plans.

The general Python trading service independently enforces the three-contract allowlist. No Alpha strategy, candidate, or scheduler may create new positions. See [Agent assignments](AGENTS.md).
