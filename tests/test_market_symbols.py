"""Symbol discovery: Binance pairs, Alpaca stocks (config-gated), staleness and the public-history route."""
from __future__ import annotations

import asyncio

import httpx
import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.integrations.bybit import BybitClient
from app.market import binance_hosts as bh
from app.market import symbols as sym
from app.market.service import MarketService

INFO = {"symbols": [
    {"symbol": "BTCUSDT", "status": "TRADING", "baseAsset": "BTC", "quoteAsset": "USDT", "isSpotTradingAllowed": True},
    {"symbol": "ETHBTC", "status": "TRADING", "baseAsset": "ETH", "quoteAsset": "BTC", "isSpotTradingAllowed": True},
    {"symbol": "NEWUSDT", "status": "TRADING", "baseAsset": "NEW", "quoteAsset": "USDT", "isSpotTradingAllowed": True},
    {"symbol": "OLDUSDT", "status": "BREAK", "baseAsset": "OLD", "quoteAsset": "USDT", "isSpotTradingAllowed": True},
    {"symbol": "MARGINONLYUSDT", "status": "TRADING", "baseAsset": "M", "quoteAsset": "USDT", "isSpotTradingAllowed": False},
]}
ASSETS = [{"symbol": "AAPL", "name": "Apple Inc.", "exchange": "NASDAQ", "tradable": True},
          {"symbol": "HALT", "name": "Halted Corp", "exchange": "NYSE", "tradable": False}]


def transport(payload, status=200):
    return httpx.MockTransport(lambda req: httpx.Response(status, json=payload))


@pytest.fixture(autouse=True)
def clear_cache(monkeypatch):
    monkeypatch.delenv("ETI_BINANCE_PUBLIC_HOSTS", raising=False)
    sym._cache.clear()
    bh.reset()
    yield
    sym._cache.clear()
    bh.reset()


def settings(**kw):
    return Settings(_env_file=None, **kw)


def test_binance_lists_only_tradable_spot_pairs():
    items = asyncio.run(sym._fetch_binance(transport(INFO)))
    assert [i["symbol"] for i in items] == ["BTCUSDT", "ETHBTC", "NEWUSDT"]
    assert items[1]["base"] == "ETH" and items[1]["quote"] == "BTC"


def test_symbol_list_survives_a_blocked_first_host_and_reports_which_host_served_it():
    def handler(req):
        if req.url.host == "api.binance.com":
            return httpx.Response(451, json={"msg": "restricted location"})
        return httpx.Response(200, json=INFO)
    items, meta = asyncio.run(sym.get_source("binance", settings(), transport=httpx.MockTransport(handler)))
    assert len(items) == 3 and meta["status"] == "ok" and meta["host"] == "https://api-gcp.binance.com"


def test_symbol_list_says_location_block_when_every_host_refuses():
    items, meta = asyncio.run(sym.get_source("binance", settings(), transport=transport({"msg": "no"}, 451)))
    assert items == [] and meta["status"] == "unavailable" and "location" in meta["message"]


def test_search_by_text_and_quote_prefers_prefix_matches():
    items = asyncio.run(sym._fetch_binance(transport(INFO)))
    assert [i["symbol"] for i in sym.search(items, "eth")] == ["ETHBTC"]
    assert [i["symbol"] for i in sym.search(items, quote="usdt")] == ["BTCUSDT", "NEWUSDT"]
    assert [i["symbol"] for i in sym.search(items, "BTC")] == ["BTCUSDT", "ETHBTC"]


def test_alpaca_is_not_configured_without_keys_and_never_fakes_a_list():
    items, meta = asyncio.run(sym.get_source("alpaca", settings(alpaca_api_key=None, alpaca_secret_key=None)))
    assert items == [] and meta["status"] == "not_configured"


def test_alpaca_lists_only_tradable_stocks_when_configured():
    s = settings(alpaca_api_key="k", alpaca_secret_key="s")
    items = asyncio.run(sym._fetch_alpaca(s, transport(ASSETS)))
    assert [i["symbol"] for i in items] == ["AAPL"] and items[0]["name"] == "Apple Inc."
    assert [i["symbol"] for i in sym.search(items, "apple")] == ["AAPL"]


def test_failure_without_cache_is_unavailable_and_with_cache_is_labelled_stale(monkeypatch):
    async def boom(*a, **k):
        raise RuntimeError("down")
    monkeypatch.setattr(sym, "_fetch_binance", boom)
    items, meta = asyncio.run(sym.get_source("binance", settings()))
    assert items == [] and meta["status"] == "unavailable"

    sym._cache["binance"] = {"items": [{"provider": "binance", "symbol": "BTCUSDT", "quote": "USDT"}], "at": 0.0}  # long expired
    items, meta = asyncio.run(sym.get_source("binance", settings()))
    assert len(items) == 1 and meta["status"] == "stale"


def test_fresh_cache_is_used_and_refresh_respects_the_minimum_interval(monkeypatch):
    calls = []

    async def fake(*a, **k):
        calls.append(1)
        return [{"provider": "binance", "symbol": "BTCUSDT", "quote": "USDT"}]
    monkeypatch.setattr(sym, "_fetch_binance", fake)
    asyncio.run(sym.get_source("binance", settings()))
    asyncio.run(sym.get_source("binance", settings()))
    asyncio.run(sym.get_source("binance", settings(), refresh=True))   # < 60s old: served from cache
    assert len(calls) == 1


@pytest.fixture()
def client():
    from app.main import app
    return TestClient(app)


def test_symbols_endpoint_returns_only_the_fixed_portfolios_without_exchange_sync(client, monkeypatch):
    def fail(*args, **kwargs):
        raise AssertionError("fixed portfolio endpoint must not call exchange discovery")
    monkeypatch.setattr(sym, "ensure_sync_started", fail)
    monkeypatch.setattr(sym, "get_source", fail)
    r = client.get("/api/market/symbols", params={"provider": "bitget", "limit": 100, "offset": 0}).json()
    assert r["total"] == 3
    assert {row["symbol"] for row in r["items"]} == {"XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"}
    assert {row["portfolio"] for row in r["items"]} == {"gold", "gbp", "eur"}
    assert r["sync"]["enabled"] is False
    assert client.get("/api/market/symbols", params={"provider": "binance"}).json()["total"] == 0
    assert client.get("/api/market/symbols", params={"provider": "bitget", "q": "GBP"}).json()["total"] == 1
    assert client.get("/api/market/symbols", params={"limit": 501}).status_code == 422
    assert client.get("/api/market/symbols", params={"provider": "kraken"}).status_code == 422
    status = client.get("/api/market/symbols/sync-status").json()
    assert status["enabled"] is False and status["symbols"] == ["XAUUSDT", "GBPUSDUSDT", "EURUSDUSDT"]


KLINES = [[1700000000000 + i * 3600000, "1", "2", "0.5", "1.5", "10", 1700003599999 + i * 3600000, "0", 1, "0", "0", "0"]
          for i in range(3)]


def test_public_history_returns_candles_and_names_the_host_that_served_them(client, monkeypatch):
    async def fake(path, params=None, transport=None, timeout=15.0):
        assert path == "/api/v3/klines" and params["symbol"] == "BTCUSDT"
        return KLINES, "https://api1.binance.com"
    monkeypatch.setattr(bh, "get_json", fake)
    r = client.get("/api/market/public-history", params={"provider": "binance", "symbol": "btcusdt", "interval": "1h", "limit": 3})
    assert r.status_code == 200 and r.headers["x-binance-host"] == "api1.binance.com"
    j = r.json()
    assert len(j) == 3 and j[0]["close"] == 1.5 and j[0]["symbol"] == "BTCUSDT" and "data_status" in j[0]


def test_public_history_error_mapping(client, monkeypatch):
    assert client.get("/api/market/public-history", params={"symbol": "BTC USDT;"}).status_code == 422

    async def bad(*a, **k):
        raise bh.BinanceBadRequest(400)
    monkeypatch.setattr(bh, "get_json", bad)
    assert client.get("/api/market/public-history", params={"provider": "binance", "symbol": "NOPEUSDT"}).status_code == 404

    async def blocked(*a, **k):
        raise bh.BinanceUnavailable([("https://api.binance.com", "HTTP 451")])
    monkeypatch.setattr(bh, "get_json", blocked)
    r = client.get("/api/market/public-history", params={"provider": "binance", "symbol": "BTCUSDT"})
    assert r.status_code == 502 and "location" in r.json()["detail"]

    async def junk(*a, **k):
        return {"not": "a list"}, "https://api.binance.com"
    monkeypatch.setattr(bh, "get_json", junk)
    assert client.get("/api/market/public-history", params={"provider": "binance", "symbol": "BTCUSDT"}).status_code == 502


def test_binance_hosts_status_endpoint_excludes_binance_us(client):
    j = client.get("/api/market/binance-hosts").json()
    assert j["hosts"] and all("binance.us" not in h for h in j["hosts"]) and "binance.us" in j["excluded"]


def test_chart_page_uses_symbol_search_and_public_history_without_synthetic_data(client):
    js = client.get("/static/market3d.js").text
    assert "/api/market/symbols" in js and "/api/market/public-history" in js and "Math.random" not in js
    html = client.get("/static/market3d.html").text
    assert 'id="symlist"' in html and 'id="prov"' in html


def test_bybit_catalogue_paginates_spot_linear_and_inverse_instruments():
    calls = []

    def handler(req):
        params = dict(req.url.params)
        category, cursor = params["category"], params.get("cursor")
        calls.append((category, cursor))
        rows = {
            ("spot", None): [{"symbol": "BTCUSDT", "baseCoin": "BTC", "quoteCoin": "USDT",
                              "status": "Trading", "marginTrading": "both"}],
            ("spot", "spot-next"): [{"symbol": "ETHUSDT", "baseCoin": "ETH", "quoteCoin": "USDT",
                                     "status": "Trading", "marginTrading": "none"}],
            ("linear", None): [{"symbol": "BTCUSDT", "baseCoin": "BTC", "quoteCoin": "USDT",
                                "status": "Trading", "contractType": "LinearPerpetual"}],
            ("inverse", None): [{"symbol": "BTCUSD", "baseCoin": "BTC", "quoteCoin": "USD",
                                 "status": "Trading", "contractType": "InversePerpetual"}],
        }[(category, cursor)]
        next_cursor = "spot-next" if category == "spot" and cursor is None else ""
        return httpx.Response(200, json={"retCode": 0, "result": {"list": rows, "nextPageCursor": next_cursor}})

    items = asyncio.run(sym._fetch_bybit(httpx.MockTransport(handler)))
    assert ("spot", "spot-next") in calls
    assert {row["market"] for row in items} == {"spot", "linear", "inverse"}
    assert {row["symbol"] for row in items if row["market"] == "spot"} == {"BTCUSDT", "ETHUSDT"}
    assert next(row for row in items if row["symbol"] == "BTCUSDT" and row["market"] == "spot")["margin_eligible"] is True
    assert next(row for row in items if row["market"] == "linear")["symbol"] == "BTCUSDT"
    assert next(row for row in items if row["market"] == "inverse")["symbol"] == "BTCUSD"


def test_bybit_derivatives_context_api_returns_funding_and_open_interest(client, monkeypatch):
    async def fake(self, symbol, category="linear", interval="1h", limit=50):
        return {
            "provider": "bybit", "symbol": symbol, "category": category,
            "funding": {"funding_rate": 0.0001, "funding_time": 1700000000000},
            "open_interest": [{"timestamp": 1000, "open_interest": 10.0},
                              {"timestamp": 2000, "open_interest": 12.0}],
            "open_interest_interval": interval, "open_interest_sample_count": min(2, limit),
            "latest_open_interest": {"timestamp": 2000, "open_interest": 12.0},
            "open_interest_change_fraction": 0.2, "read_only": True,
        }

    monkeypatch.setattr(MarketService, "get_derivatives_context", fake)
    response = client.get("/api/market/bybit/derivatives-context",
                          params={"symbol": "BTCUSDT", "category": "linear", "interval": "1h", "limit": 20})
    assert response.status_code == 200
    body = response.json()
    assert body["provider"] == "bybit" and body["category"] == "linear"
    assert body["funding"]["funding_rate"] == 0.0001
    assert body["latest_open_interest"]["open_interest"] == 12.0
    assert body["read_only"] is True


def test_bybit_derivatives_context_api_rejects_spot_and_invalid_intervals(client):
    assert client.get("/api/market/bybit/derivatives-context",
                      params={"symbol": "BTCUSDT", "category": "spot"}).status_code == 422
    assert client.get("/api/market/bybit/derivatives-context",
                      params={"symbol": "BTCUSDT", "category": "linear", "interval": "2h"}).status_code == 422


def test_bybit_public_proxy_forwards_only_allowlisted_market_data(client, monkeypatch):
    async def fake_payload(self, path, params):
        assert path == "/v5/market/kline"
        assert params == {"category": "linear", "symbol": "BTCUSDT", "interval": "60", "limit": "10"}
        return {"retCode": 0, "retMsg": "OK", "result": {"list": [["1", "100", "102", "99", "101", "5"]]}}
    monkeypatch.setattr("app.api.market_symbols.BybitClient.get_public_payload", fake_payload)
    response = client.get("/api/market/bybit/proxy/kline",
                          params={"category": "linear", "symbol": "BTCUSDT", "interval": "60", "limit": "10"})
    assert response.status_code == 200
    assert response.json()["retCode"] == 0
    assert response.json()["result"]["list"][0][4] == "101"


def test_bybit_public_proxy_rejects_unapproved_paths_parameters_and_categories(client):
    assert client.get("/api/market/bybit/proxy/private").status_code == 422
    assert client.get("/api/market/bybit/proxy/kline",
                      params={"category": "linear", "symbol": "BTCUSDT", "interval": "60", "api_key": "leak"}).status_code == 422
    assert client.get("/api/market/bybit/proxy/kline",
                      params={"category": "option", "symbol": "BTCUSDT", "interval": "60"}).status_code == 422
    assert client.get("/api/market/bybit/proxy/kline",
                      params={"category": "linear", "symbol": "../../private", "interval": "60"}).status_code == 422


def test_bybit_egress_region_reports_fly_machine_region(client, monkeypatch):
    monkeypatch.setenv("FLY_REGION", "fra")
    response = client.get("/api/market/bybit/region")
    assert response.status_code == 200
    assert response.json()["egress_region"] == "fra"
    assert response.json()["read_only"] is True
    assert response.json()["account_residency_unchanged"] is True


def test_bybit_public_client_retries_secondary_global_host_from_frankfurt(monkeypatch):
    hosts = []

    def handler(request):
        hosts.append(request.url.host)
        if request.url.host == "api.bybit.com":
            return httpx.Response(403, request=request, text="blocked")
        return httpx.Response(200, request=request, json={
            "retCode": 0, "retMsg": "OK",
            "result": {"category": "spot", "list": [["1", "100", "102", "99", "101", "5"]]},
        })

    transport = httpx.MockTransport(handler)
    real_client = httpx.AsyncClient
    monkeypatch.setattr(
        "app.integrations.bybit.client.httpx.AsyncClient",
        lambda **kwargs: real_client(transport=transport, **kwargs),
    )
    result = asyncio.run(BybitClient(settings()).get_public_payload(
        "/v5/market/kline",
        {"category": "spot", "symbol": "BTCUSDT", "interval": "1", "limit": "1"},
    ))
    assert result["retCode"] == 0
    assert hosts == ["api.bybit.com", "api.bytick.com"]
