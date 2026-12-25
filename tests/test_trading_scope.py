import pytest

from app.trading_scope import ALLOWED_TRADING_SYMBOLS, is_enabled_trading_symbol, normalize_trading_symbol, trading_scope_error


@pytest.mark.parametrize("symbol", ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT", "xauusdt", " gbpusdusdt "])
def test_only_the_three_portfolio_contracts_are_enabled(symbol):
    assert is_enabled_trading_symbol(symbol)


@pytest.mark.parametrize("symbol", ["BTCUSDT", "ETHUSDT", "SOLUSDT", "USDJPYUSDT", "AAPL", "", "XAU/USD"])
def test_every_other_symbol_is_outside_the_trading_universe(symbol):
    assert not is_enabled_trading_symbol(symbol)
    assert normalize_trading_symbol(symbol) in trading_scope_error(symbol)


def test_allowlist_is_exactly_the_three_portfolios():
    assert ALLOWED_TRADING_SYMBOLS == {"XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"}
