# Prediction Ledger

The prediction ledger remains an append-only accountability and research store. Prediction creation and read/verification APIs may be used by authorized callers, but the automatic prediction resolver job is not started by the production FastAPI application.

The ledger is not a trading agent and cannot submit orders. It does not expand the fixed Gold, GBP and EUR trading universe. Automated entries are restricted to the six assigned portfolio agents.

Existing prediction and outcome rows are retained. Resolution may be performed through explicit operational workflows; there is no background all-symbol resolver consuming recurring database operations.
