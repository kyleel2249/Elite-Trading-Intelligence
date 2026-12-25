/**
 * Unified Trading Account (BITGET_ACCOUNT_MODE=uta). A UTA key is refused by the Classic /api/v2 account endpoints, so each
 * signed call is translated to /api/v3 here and the answer is returned in the Classic shape the rest of the app reads.
 * Docs: https://www.bitget.com/docs/classic/uta-api-upgrade-guide
 */
export const isUta = (env: any): boolean => String(env?.BITGET_ACCOUNT_MODE ?? "").trim().toLowerCase() === "uta";

const HOSTS = ["https://api.bitget.com", "https://capi.bitget.com"];
/** Only Bitget's own hosts are accepted, so a wrong variable can never send signed headers elsewhere. */
export const bitgetBase = (env: any): string => {
  const url = String(env?.BITGET_BASE_URL ?? "").trim().replace(/\/+$/, "");
  return HOSTS.includes(url) ? url : HOSTS[0];
};

export const UTA_GET = [
  "/api/v3/account/assets", "/api/v3/account/settings", "/api/v3/position/current-position", "/api/v3/position/history-position",
  "/api/v3/trade/unfilled-orders", "/api/v3/trade/history-orders", "/api/v3/trade/fills", "/api/v3/trade/order-info",
  "/api/v3/trade/unfilled-strategy-orders",
];
export const UTA_POST = [
  "/api/v3/account/set-leverage", "/api/v3/trade/place-order", "/api/v3/trade/cancel-order", "/api/v3/trade/close-positions",
  "/api/v3/trade/place-strategy-order", "/api/v3/trade/modify-strategy-order", "/api/v3/trade/cancel-strategy-order",
];

type Params = Record<string, string | number | undefined>;
export interface UtaRead { path: string; params: Params; shape: (data: any) => any; paginate?: { symbol: string } }

const list = (d: any): any[] => (Array.isArray(d) ? d : Array.isArray(d?.list) ? d.list : []);
const category = (p: Params) => String(p.productType ?? "USDT-FUTURES").toUpperCase();
const MONTH = 30 * 86400_000;
/** Bitget refuses a window longer than 30 days. */
const since = (p: Params, now: number) => (p.startTime === undefined ? undefined : Math.max(Number(p.startTime), Number(p.endTime ?? now) - MONTH + 60_000));

const order = (o: any) => ({ ...o, size: o.qty, baseVolume: o.cumExecQty, status: o.orderStatus, cTime: o.createdTime, uTime: o.updatedTime });
const orders = (d: any) => ({ entrustedList: list(d).map(order), endId: d?.cursor ?? "" });

const position = (p: any) => {
  const size = Number(p.total), mark = Number(p.markPrice), lever = Number(p.leverage);
  const margin = p.marginMode === "isolated" ? p.positionBalance : lever > 0 ? String((size * mark) / lever) : "";
  return {
    ...p, holdSide: p.posSide, openPriceAvg: p.avgPrice, unrealizedPL: p.unrealisedPnl, posMode: p.holdMode,
    marginSize: margin, cTime: p.createdTime, uTime: p.updatedTime,
  };
};

const closedPosition = (h: any) => ({
  ...h, holdSide: h.posSide, openAvgPrice: h.openPriceAvg, closeAvgPrice: h.closePriceAvg, pnl: h.cumRealisedPnl,
  openFee: h.openFeeTotal, closeFee: h.closeFeeTotal, ctime: h.createdTime, utime: h.updatedTime,
});

const fill = (f: any) => ({
  ...f, tradeId: f.execId, price: f.execPrice, priceAvg: f.execPrice, baseVolume: f.execQty, size: f.execQty,
  quoteVolume: f.execValue, amount: f.execValue, profit: f.execPnl, cTime: f.createdTime,
});

/**
 * A position TPSL order as Classic plan rows. A stop is shown as a trailing row from the price it trails:
 * compliantTrailing then decides whether it locks in profit.
 */
export function planRows(data: any, callbackPct: number): any[] {
  return list(data).flatMap((o) => {
    const out: any[] = [], stop = Number(o.stopLoss), target = Number(o.takeProfit), d = String(o.posSide) === "short" ? -1 : 1;
    const base = { ...o, size: o.qty === "0" ? "" : o.qty, planStatus: o.status };
    if (stop > 0) out.push({ ...base, planType: "moving_plan", triggerPrice: String(+(stop / (1 - (d * callbackPct) / 100)).toPrecision(12)), callbackRatio: String(callbackPct) });
    if (target > 0) out.push({ ...base, planType: "pos_profit", triggerPrice: String(o.takeProfit) });
    return out;
  });
}

/** Translation of one Classic read, or null when the path works unchanged on a UTA account. */
export function utaRead(path: string, p: Params, now = Date.now(), callbackPct = 0.5): UtaRead | null {
  const symbol = p.symbol === undefined ? undefined : String(p.symbol);
  const page = { limit: p.limit, cursor: p.idLessThan };
  if (path === "/api/v2/mix/account/accounts") return {
    path: "/api/v3/account/assets", params: {},
    shape: (d) => {
      const coins = list(d?.assets), kind = category(p);
      if (kind === "COIN-FUTURES") return coins.map((a) => ({ marginCoin: a.coin, accountEquity: a.equity, available: a.available }));
      const coin = kind === "USDC-FUTURES" ? "USDC" : "USDT";
      return [{ marginCoin: coin, accountEquity: d?.usdtEquity, usdtEquity: d?.usdtEquity, available: coins.find((a) => a.coin === coin)?.available ?? "0", unrealizedPL: d?.usdtUnrealisedPnl }];
    },
  };
  if (path === "/api/v2/spot/account/assets" || /^\/api\/v2\/margin\/(crossed|isolated)\/account\/assets$/.test(path)) return {
    path: "/api/v3/account/assets", params: {},
    shape: (d) => list(d?.assets).map((a) => ({ ...a, frozen: a.locked, usdtValue: a.usdValue })),
  };
  if (path === "/api/v2/mix/account/account") return {
    path: "/api/v3/account/settings", params: {},
    shape: (d) => {
      const config = (d?.symbolConfigList ?? []).find((c: any) => c.symbol === symbol && c.category === category(p));
      return { marginMode: config?.marginMode ?? "crossed", posMode: d?.holdMode, leverage: config?.leverage };
    },
  };
  if (path === "/api/v2/mix/position/all-position") return { path: "/api/v3/position/current-position", params: { category: category(p) }, shape: (d) => list(d).map(position) };
  if (path === "/api/v2/mix/position/history-position") return {
    path: "/api/v3/position/history-position", params: { category: category(p), ...page },
    shape: (d) => ({ list: list(d).map(closedPosition), endId: d?.cursor ?? "" }),
  };
  if (path === "/api/v2/mix/order/orders-plan-pending") return {
    path: "/api/v3/trade/unfilled-strategy-orders", params: { category: category(p), type: "tpsl" },
    shape: (d) => ({ entrustedList: planRows(d, callbackPct) }),
  };
  if (path === "/api/v2/mix/order/detail" || path === "/api/v2/spot/trade/orderInfo") return {
    path: "/api/v3/trade/order-info", params: { orderId: p.orderId, clientOid: p.clientOid }, shape: (d) => (d ? order(d) : d),
  };
  const margin = /^\/api\/v2\/margin\/(crossed|isolated)\/(fills|history-orders|open-orders)$/.exec(path);
  const kind = path.startsWith("/api/v2/spot/") ? "SPOT" : margin ? "MARGIN" : category(p);
  if (path === "/api/v2/mix/order/orders-pending" || path === "/api/v2/spot/trade/unfilled-orders" || margin?.[2] === "open-orders")
    return { path: "/api/v3/trade/unfilled-orders", params: { category: kind, symbol, ...page }, shape: orders };
  if (path === "/api/v2/mix/order/orders-history" || path === "/api/v2/spot/trade/history-orders" || margin?.[2] === "history-orders")
    return { path: "/api/v3/trade/history-orders", params: { category: kind, symbol, startTime: since(p, now), endTime: p.endTime, ...page }, shape: orders };
  if (path === "/api/v2/mix/order/fills" || path === "/api/v2/spot/trade/fills" || margin?.[2] === "fills") return {
    path: "/api/v3/trade/fills", params: { category: kind, startTime: since(p, now), endTime: p.endTime, limit: p.limit, cursor: p.idLessThan },
    // The UTA fill history cannot be filtered by symbol, so the caller follows the cursor and this keeps the asked one.
    ...(symbol ? { paginate: { symbol } } : {}),
    shape: (d) => ({ fillList: list(d).map(fill) }),
  };
  return null;
}

export interface UtaWrite { skip?: boolean; path: string; payload: Record<string, unknown>; shape?: (data: any) => any }
const opposite = (side: unknown) => (side === "buy" ? "sell" : "buy");
const compact = (o: Record<string, unknown>) => Object.fromEntries(Object.entries(o).filter(([, v]) => v !== undefined && v !== ""));

/**
 * Translation of one Classic write. Classic names the position by `side` and closes with `tradeSide`; UTA names it by
 * `posSide` and closes with the opposite side (hedge mode) or `reduceOnly` (one-way mode).
 */
export async function utaWrite(path: string, p: Record<string, any>, holdMode: () => Promise<string | undefined>): Promise<UtaWrite> {
  const kind = String(p.productType ?? "USDT-FUTURES").toUpperCase();
  if (path === "/api/v2/mix/account/set-margin-mode") return { skip: true, path, payload: p }; // UTA takes marginMode on each order.
  if (path === "/api/v2/mix/account/set-leverage") return {
    path: "/api/v3/account/set-leverage",
    payload: compact({ category: kind, symbol: p.symbol, leverage: p.leverage, longLeverage: p.longLeverage, shortLeverage: p.shortLeverage, marginMode: p.marginMode, posSide: p.posSide }),
  };
  if (path === "/api/v2/mix/order/place-order") {
    const mode = await holdMode();
    if (mode !== "hedge_mode" && mode !== "one_way_mode") throw new Error("uta_hold_mode_unknown");
    const hedge = mode === "hedge_mode", closing = p.tradeSide === "close";
    return {
      path: "/api/v3/trade/place-order",
      payload: compact({
        category: kind, symbol: p.symbol, qty: p.size, price: p.price, orderType: p.orderType, timeInForce: p.force, clientOid: p.clientOid, marginMode: p.marginMode,
        side: hedge && closing ? opposite(p.side) : p.side,
        posSide: hedge ? (p.side === "buy" ? "long" : "short") : undefined,
        reduceOnly: !hedge && (closing || p.reduceOnly === "YES") ? "yes" : undefined,
        takeProfit: p.presetStopSurplusPrice,
      }),
    };
  }
  const margin = /^\/api\/v2\/margin\/(crossed|isolated)\/place-order$/.test(path);
  if (path === "/api/v2/spot/trade/place-order" || margin) return {
    path: "/api/v3/trade/place-order",
    payload: compact({ category: margin ? "MARGIN" : "SPOT", symbol: p.symbol, side: p.side, orderType: p.orderType, timeInForce: p.force, price: p.price, qty: p.size ?? p.baseSize ?? p.quoteSize, clientOid: p.clientOid }),
  };
  if (path === "/api/v2/mix/order/cancel-order" || path === "/api/v2/spot/trade/cancel-order") return {
    path: "/api/v3/trade/cancel-order",
    payload: compact({ category: path.includes("/spot/") ? "SPOT" : kind, orderId: p.orderId, clientOid: p.clientOid }),
  };
  if (path === "/api/v2/mix/order/close-positions") return {
    path: "/api/v3/trade/close-positions",
    payload: compact({ category: kind, symbol: p.symbol, posSide: p.holdSide }),
    shape: (d) => ({ ...d, failureList: list(d).filter((x) => x.code && x.code !== "00000").map((x) => ({ errorMsg: x.msg })) }),
  };
  if (path.startsWith("/api/v3/")) return { path, payload: p };
  throw new Error("uta_path_not_supported");
}
