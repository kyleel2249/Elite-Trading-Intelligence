"""Canonical production trading universe shared by every Python execution surface."""
from __future__ import annotations

ALLOWED_TRADING_SYMBOLS = frozenset({"XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"})


def normalize_trading_symbol(symbol: str) -> str:
    return str(symbol or "").strip().upper()


def is_enabled_trading_symbol(symbol: str) -> bool:
    return normalize_trading_symbol(symbol) in ALLOWED_TRADING_SYMBOLS


def trading_scope_error(symbol: str) -> str:
    return (
        f"New exposure is restricted to {', '.join(sorted(ALLOWED_TRADING_SYMBOLS))}; "
        f"{normalize_trading_symbol(symbol) or '(empty symbol)'} is outside the active portfolio universe."
    )
