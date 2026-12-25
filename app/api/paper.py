"""Internal paper exchange API. No exchange credentials, no real money; every reply states INTERNAL_PAPER.

Authorization (see app/security/execution_auth.py): order-changing routes accept an automatically issued
INTERNAL PAPER session (HttpOnly cookie, no manual token) or the operator X-API-Key, and are re-validated at the
engine boundary. Destructive account reset stays operator-only. Live is never reachable from here.
"""
from __future__ import annotations

import logging
from typing import Literal, Optional

from fastapi import APIRouter, Depends, HTTPException, Query, Request, Response
from pydantic import BaseModel, Field

from app.config import Settings, get_settings
from app.paper import mode as M
from app.paper.runtime import get_exchange, get_tick_job, shape_result
from app.security.auth import require_api_key
from app.security.execution_auth import INTERNAL_PAPER as ENV_PAPER, authorize, execution_gate
from app.trading_scope import is_enabled_trading_symbol, trading_scope_error

logger = logging.getLogger("eti.api.paper")
router = APIRouter(prefix="/api/paper", tags=["internal-paper"])

_SYM = r"^[A-Za-z0-9._/-]{1,32}$"
_LABEL = M.LABELS[M.INTERNAL_PAPER]


class PaperOrderIn(BaseModel):
    symbol: str = Field(..., pattern=_SYM)
    side: Literal["buy", "sell"]
    type: Literal["market", "limit", "stop", "take_profit"] = "market"
    qty: float = Field(..., gt=0, allow_inf_nan=False)
    limit_price: Optional[float] = Field(default=None, gt=0, allow_inf_nan=False)
    trigger_price: Optional[float] = Field(default=None, gt=0, allow_inf_nan=False)
    time_in_force: Optional[Literal["gtc", "ioc"]] = None
    client_order_id: Optional[str] = Field(default=None, max_length=64, pattern=r"^[A-Za-z0-9_-]+$")
    expire_seconds: Optional[float] = Field(default=None, gt=0, le=7 * 86400, allow_inf_nan=False)
    strategy: str = Field(default="manual", max_length=40)
    thesis: Optional[str] = Field(default=None, max_length=2000)
    # Capital Protection inputs (validated, never trusted): a stop-loss is mandatory on entries.
    stop_loss: Optional[float] = Field(default=None, gt=0, allow_inf_nan=False)
    take_profit: Optional[float] = Field(default=None, gt=0, allow_inf_nan=False)
    strategy_id: Optional[str] = Field(default=None, max_length=128)
    atr_pct: Optional[float] = Field(default=None, gt=0, allow_inf_nan=False)

    def engine_kwargs(self) -> dict:
        return {"symbol": self.symbol, "side": self.side, "qty": self.qty, "order_type": self.type, "limit_price": self.limit_price,
                "trigger_price": self.trigger_price, "tif": self.time_in_force, "client_order_id": self.client_order_id,
                "expire_seconds": self.expire_seconds, "strategy": self.strategy, "thesis": self.thesis}


class OcoIn(BaseModel):
    symbol: str = Field(..., pattern=_SYM)
    qty: float = Field(..., gt=0, allow_inf_nan=False)
    stop_price: float = Field(..., gt=0, allow_inf_nan=False)
    take_profit_price: float = Field(..., gt=0, allow_inf_nan=False)
    client_order_id: Optional[str] = Field(default=None, max_length=48, pattern=r"^[A-Za-z0-9_-]+$")
    thesis: Optional[str] = Field(default=None, max_length=2000)


class ResetIn(BaseModel):
    confirm: Literal["RESET"]
    starting_cash: Optional[float] = Field(default=None, gt=0, le=1e9, allow_inf_nan=False)


class FlattenIn(BaseModel):
    confirm: Literal["FLATTEN"]


@router.get("/status")
async def status(settings: Settings = Depends(get_settings)):
    ex = get_exchange(); cfg = ex.cfg
    return {
        "default_mode": M.INTERNAL_PAPER, "labels": M.LABELS,
        "modes": {
            M.INTERNAL_PAPER: {"available": True, "needs_credentials": False},
            M.EXCHANGE_TESTNET: {"available": bool(settings.binance_configured or settings.alpaca_configured), "needs_credentials": True,
                                 "binance": bool(settings.binance_configured), "alpaca": bool(settings.alpaca_configured)},
            M.EXCHANGE_LIVE: {"available": False, "reason": "live trading is not reachable from the internal paper engine; it stays disabled unless explicitly enabled and risk-gated elsewhere",
                              "live_trading_enabled": bool(settings.live_trading_enabled)},
        },
        "kill_switch": bool(settings.kill_switch), "tick_job": get_tick_job().status(),
        "simulation": {"taker_fee_bps": cfg.taker_fee_bps, "maker_fee_bps": cfg.maker_fee_bps, "base_slippage_bps": cfg.base_slippage_bps,
                       "participation": cfg.participation, "max_quote_age_s": cfg.max_quote_age_s, "max_spread_bps": cfg.max_spread_bps,
                       "max_order_pct": cfg.max_order_pct, "max_position_pct": cfg.max_position_pct, "max_open_positions": cfg.max_open_positions,
                       "min_notional": cfg.min_notional, "starting_cash": cfg.starting_cash},
    }


@router.get("/account")
async def account(tick: bool = True):
    return await get_exchange().account(tick=tick)


@router.get("/quote")
async def quote(symbol: str = Query(..., pattern=_SYM)):
    """Verified live quote the paper engine would trade against (public market data, no keys)."""
    snap = await get_exchange().quotes.get(symbol.upper())
    if snap is None:
        raise HTTPException(status_code=422, detail="no verified live quote is available for this symbol right now")
    return {"execution_mode": "INTERNAL_PAPER", "symbol": snap.symbol, "bid": snap.bid, "ask": snap.ask, "mid": snap.mid,
            "spread_bps": snap.spread_bps, "ts": snap.ts.isoformat(), "verified": snap.verified}


@router.get("/positions")
async def positions():
    a = await get_exchange().account()
    return {"execution_mode": "INTERNAL_PAPER", "positions": [p for p in a["positions"] if p["open"]]}


@router.get("/orders")
async def orders(status: Literal["all", "open", "closed"] = "all"):
    return {"execution_mode": "INTERNAL_PAPER", "orders": await get_exchange().orders(status)}


@router.get("/fills")
async def fills(limit: int = Query(100, ge=1, le=1000)):
    return {"execution_mode": "INTERNAL_PAPER", "fills": await get_exchange().fills(limit)}


@router.get("/audit")
async def audit(limit: int = Query(100, ge=1, le=1000)):
    return {"execution_mode": "INTERNAL_PAPER", "events": await get_exchange().audit(limit)}


@router.post("/orders/preview")
async def preview(body: PaperOrderIn):
    if not is_enabled_trading_symbol(body.symbol) and body.side != "sell":
        raise HTTPException(403, trading_scope_error(body.symbol))
    kw = body.engine_kwargs(); kw.pop("client_order_id", None)
    return {"execution_mode": "INTERNAL_PAPER", "mode_label": _LABEL, **await get_exchange().preview(**kw)}


async def _protection_gate(symbol: str, side: str, qty: float, price: Optional[float], stop_loss: Optional[float],
                           take_profit: Optional[float], strategy_id: Optional[str], atr_pct: Optional[float]):
    """ETI CAPITAL PROTECTION SYSTEM check for the internal paper engine. Returns (service, verdict)."""
    from app.config import get_settings
    from app.database import SessionLocal
    from app.risk.protection import OrderIntent
    from app.risk.protection_service import CapitalProtectionService
    from app.trading.service import TradingService

    settings = get_settings()
    db = SessionLocal()
    try:
        if price is None:
            snap = await get_exchange()._snap(symbol)
            price = float(snap.mid) if snap is not None else None
        intent = OrderIntent(provider="binance", environment="paper", symbol=symbol.upper(), side=side, qty=qty, price=price,
                             stop_loss=stop_loss, take_profit=take_profit, strategy_id=strategy_id, atr_pct=atr_pct,
                             order_type="limit", source="paper_api")
        protection = CapitalProtectionService(db, settings)
        verdict = await TradingService(settings, db=db).internal_paper_verdict(protection, intent)
        if not verdict.approved:
            protection._finish(intent, verdict)
        return verdict
    finally:
        db.close()


def _protection_refusal(verdict) -> dict:
    reasons = [f"[Capital Protection] {r}" for r in verdict.reasons]
    return {"status": "rejected", "accepted": False, "duplicate": False, "reasons": reasons, "execution_mode": "INTERNAL_PAPER",
            "mode_label": _LABEL, "order": {}, "fills": [], "capital_protection": verdict.to_dict()}


@router.post("/orders")
async def submit(body: PaperOrderIn, request: Request, response: Response):
    principal = await authorize(request, response, ENV_PAPER)
    if not is_enabled_trading_symbol(body.symbol):
        account = await get_exchange().account()
        existing = any(str(p.get("symbol", "")).upper() == body.symbol.upper() and p.get("open") for p in account.get("positions", []))
        if body.side != "sell" or not existing:
            raise HTTPException(403, trading_scope_error(body.symbol))
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {**body.engine_kwargs(), "op": "submit"})
    ref = body.limit_price or body.trigger_price
    verdict = await _protection_gate(body.symbol, body.side, body.qty, ref, body.stop_loss, body.take_profit, body.strategy_id, body.atr_pct)
    if not verdict.approved:
        return _protection_refusal(verdict)
    try:
        res = await get_exchange().submit(**body.engine_kwargs())
    except RuntimeError as e:
        raise HTTPException(status_code=503, detail=str(e))
    out = shape_result(res, _LABEL)
    out["capital_protection"] = verdict.to_dict()
    # Stop-loss enforcement: a filled long entry gets a resting protective stop.
    if out.get("accepted") and body.side == "buy" and body.stop_loss and not verdict.reduces_exposure and res.get("fills"):
        filled = sum(float(f.get("qty", 0.0)) for f in res["fills"])
        if filled > 0:
            sl = await get_exchange().submit(symbol=body.symbol, side="sell", qty=filled, order_type="stop",
                                             trigger_price=body.stop_loss, client_order_id=f"{(body.client_order_id or 'cps')[:40]}-sl",
                                             thesis="capital protection: protective stop")
            out["protective_stop"] = {"accepted": bool(sl.get("accepted")), "trigger_price": body.stop_loss, "reasons": sl.get("reasons", [])}
    return out


@router.post("/orders/oco")
async def submit_oco(body: OcoIn, request: Request, response: Response):
    principal = await authorize(request, response, ENV_PAPER)
    if not is_enabled_trading_symbol(body.symbol):
        account = await get_exchange().account()
        if not any(str(p.get("symbol", "")).upper() == body.symbol.upper() and p.get("open") for p in account.get("positions", [])):
            raise HTTPException(403, trading_scope_error(body.symbol))
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {**body.model_dump(), "op": "oco"})
    res = await get_exchange().submit_oco(symbol=body.symbol, qty=body.qty, stop_price=body.stop_price, take_profit_price=body.take_profit_price,
                                           client_order_id=body.client_order_id, thesis=body.thesis)
    return {"execution_mode": "INTERNAL_PAPER", "mode_label": _LABEL, **res}


@router.post("/orders/{order_id}/cancel")
async def cancel(order_id: str, request: Request, response: Response):
    if not order_id.startswith("ord-") or len(order_id) > 20:
        raise HTTPException(status_code=422, detail="invalid order id")
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {"op": "cancel", "order_id": order_id})
    res = await get_exchange().cancel(order_id)
    if not res["ok"] and res["reason"] == "unknown_order":
        raise HTTPException(status_code=404, detail="unknown order")
    return {"execution_mode": "INTERNAL_PAPER", **res}


@router.post("/orders/cancel-all")
async def cancel_all(request: Request, response: Response, symbol: Optional[str] = Query(default=None, pattern=_SYM)):
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {"op": "cancel_all", "symbol": symbol})
    return {"execution_mode": "INTERNAL_PAPER", **await get_exchange().cancel_all(symbol)}


@router.post("/flatten")
async def flatten(body: FlattenIn, request: Request, response: Response):
    """Safety control: cancel every working order and sell every available holding at the simulated market.
    It only reduces exposure, so a paper session may use it."""
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {"op": "flatten"})
    ex = get_exchange()
    canceled = (await ex.cancel_all())["canceled"]
    acct = await ex.account(tick=False)
    sold, failed = [], []
    for p in acct["positions"]:
        if p["open"] and p["available_qty"] > 0:
            r = await ex.submit(symbol=p["symbol"], side="sell", qty=p["available_qty"], order_type="market",
                                strategy="flatten", thesis="emergency flatten")
            (sold if r["accepted"] else failed).append({"symbol": p["symbol"], "qty": p["available_qty"],
                                                       "reason": (r.get("reasons") or [""])[0], "status": r["order"]["status"]})
    return {"execution_mode": "INTERNAL_PAPER", "canceled": canceled, "sold": sold, "failed": failed}


@router.post("/account/reset")
async def reset(body: ResetIn, _auth=Depends(require_api_key)):
    """Destructive (wipes history): stays operator-only; it is not a paper-session action."""
    return {"execution_mode": "INTERNAL_PAPER", **await get_exchange().reset(body.starting_cash)}


@router.post("/tick")
async def tick(request: Request, response: Response):
    principal = await authorize(request, response, ENV_PAPER)
    execution_gate(principal, ENV_PAPER, {"op": "tick"})
    return {"execution_mode": "INTERNAL_PAPER", **await get_exchange().tick()}
