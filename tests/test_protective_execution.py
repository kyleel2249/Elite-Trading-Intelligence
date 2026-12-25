"""Regression tests for the retired legacy account-level autonomous execution path."""
import pytest
from app.execution.domain import AccountPolicy, Mode, OrderIntent, Side
from app.execution.engine import ExecutionEngine
from app.execution.store import AccountRecord, InMemoryStore

@pytest.mark.asyncio
async def test_legacy_account_autonomous_entries_are_rejected_before_adapter_or_broker_access():
    store = InMemoryStore()
    policy = AccountPolicy(mode=Mode.AUTONOMOUS, autonomous_enabled=True, allowed_symbols=["XAUUSDT"],
                           allowed_strategies=["intraday"], max_order_notional=5000, max_total_notional=20000)
    store.save_account(AccountRecord("acc", "binance", "paper", policy=policy))
    adapter_calls = []
    def adapter_factory(account):
        adapter_calls.append(account.account_id)
        raise AssertionError("retired autonomous engine must not contact a broker")
    engine = ExecutionEngine(store, adapter_factory)
    result = await engine.submit_signal(OrderIntent(account_id="acc", symbol="XAUUSDT", side=Side.BUY, qty=1, strategy="intraday"))
    assert result.status == "rejected"
    assert any("Legacy account-level autonomous execution is retired" in reason for reason in result.reasons)
    assert adapter_calls == []
    assert store.list_positions("acc") == []

@pytest.mark.asyncio
async def test_intelligence_only_mode_records_analysis_without_creating_an_order():
    store = InMemoryStore()
    store.save_account(AccountRecord("acc", "binance", "paper", policy=AccountPolicy(mode=Mode.INTELLIGENCE_ONLY)))
    engine = ExecutionEngine(store, lambda account: (_ for _ in ()).throw(AssertionError("no broker access expected")))
    result = await engine.submit_signal(OrderIntent(account_id="acc", symbol="XAUUSDT", side=Side.BUY, qty=1))
    assert result.status == "analysis_only"
    assert store.list_positions("acc") == []
