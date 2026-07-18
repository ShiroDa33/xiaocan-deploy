import crypto from "crypto";
import type {
  AddressVO,
  AuthData,
  AuthOverride,
  GrabOrderResult,
  PromotionItem,
  PromotionOrder,
  PromotionOrderSummary,
  PlatformStatus,
  StoreInfo,
  UserInfo,
} from "./api-types.js";

export const BASE_URL = "https://gw.xiaocantech.com/rpc";
const PAGE_SIZE = 20;
export const PROMOTION_ORDER_PAGE_SIZE = 20;
export const REC_STORE_PAGE_SIZE = 30;

export type XiaoCanRpcErrorKind = "http" | "rpc" | "timeout" | "invalid_response";

/**
 * Structured upstream error used by bridge endpoints to distinguish an
 * expired/rejected credential from a transport failure. The public bridge
 * only exposes a small code/message projection; it never serializes this
 * object or its request headers.
 */
export class XiaoCanRpcError extends Error {
  constructor(
    message: string,
    readonly kind: XiaoCanRpcErrorKind,
    readonly httpStatus?: number,
    readonly rpcCode?: number,
  ) {
    super(message);
    this.name = "XiaoCanRpcError";
  }
}

// ---- Shared config ----

let authConfig: Partial<AuthData> = {};

export function setAuth(config: Partial<AuthData>): void {
  authConfig = { ...authConfig, ...config };
}

export function getAuth(): Partial<AuthData> {
  return { ...authConfig };
}

// ---- UUID / Nami ----

function generateNami(auth: Partial<AuthData> = authConfig): string {
  const hex = Array.from({ length: 32 }, () =>
    "0123456789abcdef"[Math.floor(Math.random() * 16)]
  ).join("");
  // silkId (1 digit) + 15 random digits = 16 chars
  const silkId = String(auth.silkId ?? 0).slice(0, 1);
  return silkId + hex.slice(0, 15);
}

// ---- Auth hash ----

function md5(input: string): string {
  return crypto.createHash("md5").update(input).digest("hex");
}

function generateAshe(server: string, method: string, ts: number, nami: string): string {
  const plain = `${server}.${method}`.toLowerCase();
  return md5(md5(plain) + ts + nami);
}

// ---- Shared headers ----

type RpcProfile = "android" | "mini";

function buildHeaders(
  server: string,
  method: string,
  profile: RpcProfile = "android",
  cityCodeOverride?: number,
  authOverride?: AuthOverride,
): Record<string, string> {
  // A bridge request must never mutate the process-wide AuthStore state. Use
  // a shallow immutable snapshot for all derived headers in this call.
  const auth = authOverride ?? authConfig;
  const nami = generateNami(auth);
  const ts = Date.now();
  const ashe = generateAshe(server, method, ts, nami);
  const city = String(cityCodeOverride ?? auth.cityCode ?? 0);

  const headers: Record<string, string> = {
    "servername": server,
    "methodname": method,
    "X-Ashe": ashe,
    "X-Nami": nami,
    "X-Garen": String(ts),
    "X-Platform": profile === "mini" ? "mini" : "Android",
    "x-Annie": "XC",
    "x-channel": "444",
    "X-Version": profile === "mini" ? "3.15.9.10" : "3.15.6.5",
    "User-Agent": profile === "mini"
      ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781(0x6700143B) NetType/WIFI MiniProgramEnv/Windows WindowsWechat/WMPF WindowsWechat(0x63090a13) UnifiedPCWindowsWechat(0xf254173b) XWEB/19027"
      : "XC;Android;3.15.6;",
    "Content-Type": "application/json; charset=utf-8",
    "X-CityCode": city,
    "X-City": city,
    "Host": "gw.xiaocantech.com",
  };

  if (profile === "mini") {
    headers["version"] = "3.15.9.10";
    headers["appid"] = "20";
    headers["X-Model"] = "microsoft microsoft";
    headers["xweb_xhr"] = "1";
    headers["Referer"] = "https://servicewechat.com/wx52ae84595214/965/page-frame.html";
  }

  // Auth headers if we have credentials
  if (auth.token) {
    headers["X-Sivir"] = auth.token;
  }
  if (auth.userId) {
    headers["X-Vayne"] = String(auth.userId);
  }
  if (auth.silkId) {
    headers["x-Teemo"] = String(auth.silkId);
  }

  return headers;
}

async function postRpc(
  server: string,
  method: string,
  body: Record<string, unknown>,
  profile: RpcProfile = "android",
  cityCodeOverride?: number,
  authOverride?: AuthOverride,
): Promise<Record<string, unknown>> {
  const headers = buildHeaders(server, method, profile, cityCodeOverride, authOverride);

  const timeoutMs = Math.max(
    1000,
    Number.parseInt(process.env.XIAOCAN_RPC_TIMEOUT_MS || "5000", 10) || 5000,
  );
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), timeoutMs);

  try {
    const resp = await fetch(BASE_URL, {
      method: "POST",
      headers,
      body: JSON.stringify(body),
      signal: controller.signal,
    });

    if (!resp.ok) {
      throw new XiaoCanRpcError(
        `XiaoCan HTTP ${resp.status}: ${resp.statusText}`,
        "http",
        resp.status,
      );
    }

    let data: Record<string, unknown>;
    try {
      data = await resp.json() as Record<string, unknown>;
    } catch {
      throw new XiaoCanRpcError(
        "XiaoCan returned an invalid JSON response",
        "invalid_response",
        resp.status,
      );
    }
    const status = data.status as { code?: number | string; msg?: string } | undefined;
    const parsedStatusCode = typeof status?.code === "number"
      ? status.code
      : (typeof status?.code === "string" && status.code.trim() !== ""
        ? Number(status.code)
        : undefined);
    const statusCode = parsedStatusCode !== undefined && Number.isFinite(parsedStatusCode)
      ? parsedStatusCode
      : undefined;
    if (statusCode === undefined) {
      throw new XiaoCanRpcError(
        "XiaoCan returned a response without a valid status code",
        "invalid_response",
        resp.status,
      );
    }
    if (statusCode !== 0) {
      throw new XiaoCanRpcError(
        `XiaoCan RPC error [${statusCode ?? "unknown"}]`,
        "rpc",
        undefined,
        statusCode,
      );
    }

    return data;
  } catch (error) {
    if (controller.signal.aborted) {
      throw new XiaoCanRpcError(
        `XiaoCan 请求超时（${timeoutMs}ms）`,
        "timeout",
      );
    }
    throw error;
  } finally {
    clearTimeout(timeout);
  }
}

// ---- Parse helpers ----

function safeDivide(a: number | null | undefined, b: number | null | undefined): number {
  if (a == null || b == null || b === 0) return 0;
  return Math.round((a / b) * 100) / 100;
}

function formatTime(hour: number, minute: number): string {
  return `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`;
}

function parsePromotion(item: PromotionItem): StoreInfo[] {
  const results: StoreInfo[] = [];
  const name = item.name ?? item.store?.name ?? "";
  const storeId = item.store?.store_id ?? 0;
  const openHours = item.store?.opening_hours ?? "";
  const promotionId = item.id ?? item.promotion_id ?? 0;
  const rebateCondition = item.rebate_condition ?? 0;
  const startHour = item.begin_hour ?? 0;
  const startMin = item.begin_min ?? 0;
  const endHour = item.end_hour ?? 0;
  const endMin = item.end_min ?? 0;
  const distanceValue = item.distance ?? 0;
  const distance = typeof distanceValue === "number"
    ? distanceValue
    : Number(distanceValue) || 0;
  const icon = item.icon ?? item.store?.icon ?? "";
  const address = item.store?.address ?? "";
  const lat = item.store?.latitude;
  const lng = item.store?.longitude;

  const base = {
    name,
    storeId,
    promotionId,
    startTime: formatTime(startHour, startMin),
    endTime: formatTime(endHour, endMin),
    openHours,
    rebateCondition,
    distance,
    icon,
    address,
    latitude: lat,
    longitude: lng,
  };

  // 美团 (type 1)
  const mt = asPlatformStatus(item.meituan_status);
  if (mt && mt.status !== 0) {
    results.push({
      ...base,
      type: 1,
      leftNumber: mt.stock ?? 0,
      price: safeDivide(mt.price, 100),
      rebatePrice: safeDivide(mt.rebate, 100),
    });
  }

  // 饿了么 (type 2)
  const elm = asPlatformStatus(item.eleme_status);
  if (elm && elm.status !== 0) {
    results.push({
      ...base,
      type: 2,
      leftNumber: elm.stock ?? 0,
      price: safeDivide(elm.price, 100),
      rebatePrice: safeDivide(elm.rebate, 100),
    });
  }

  // 京东/第三方 (type 3)
  const tp = item.tp_promotion;
  if (tp && tp.tp_status !== 0 && tp.tp_status !== undefined) {
    results.push({
      ...base,
      type: 3,
      leftNumber: tp.stock ?? 0,
      price: safeDivide(tp.price, 100),
      rebatePrice: safeDivide(tp.rebate, 100),
    });
  }

  return results;
}

function asPlatformStatus(value: PlatformStatus | number | undefined): PlatformStatus | undefined {
  return value !== null && typeof value === "object" ? value : undefined;
}

// ---- Public API ----

// 探索页面搜索（App 主要在用这个）
export async function searchStores(params: {
  lat: number;
  lng: number;
  distItem?: number;
  pageNum?: number;
  pageSize?: number;
  isCanOrder?: boolean;
}): Promise<StoreInfo[]> {
  const data = await postRpc("SilkwormExplore", "ExploreMobile.ListExplorePromotionByFilter", {
    silk_id: authConfig.silkId ?? 0,
    loc: { lat: params.lat, lng: params.lng },
    dist_item: params.distItem ?? 30000,
    page: {
      page_num: params.pageNum ?? 1,
      page_size: params.pageSize ?? PAGE_SIZE,
    },
    filter: {
      data_type: 1,
      is_can_order: params.isCanOrder ?? true,
      ids: [],
    },
  });

  const list = data.list as PromotionItem[] | undefined;
  if (!list) return [];
  return list.flatMap(parsePromotion);
}

// 关键词搜索
export async function searchByKeyword(
  keyword: string,
  lat: number,
  lng: number,
  number = 20,
  offset = 0
): Promise<StoreInfo[]> {
  const data = await postRpc("SilkwormFusion", "FusionService.SearchPromotions", {
    number,
    offset,
    silk_id: authConfig.silkId ?? 0,
    lon: lng,
    keyword,
    lat,
  });

  const promotions = data.promotions as PromotionItem[] | undefined;
  if (!promotions) return [];
  return promotions.flatMap(parsePromotion);
}

// 旧版店铺列表
export async function getStoreList(
  lat: number,
  lng: number,
  offset = 0,
  number = PAGE_SIZE
): Promise<StoreInfo[]> {
  const data = await postRpc("Silkworm", "SilkwormService.GetStorePromotionList", {
    store_id: null,
    pcs: null,
    offset,
    ticket: null,
    mills: null,
    latitude: lat,
    city_code: null,
    store_platform: null,
    store_type: null,
    redPack: null,
    promotion_sort: 4,
    has_bonus_stock: null,
    number,
    rand_str: null,
    promotion_filter: null,
    promotion_category: null,
    silk_id: authConfig.silkId ?? 0,
    categories: null,
    store_category: null,
    search_word: null,
    longitude: lng,
    rec_stamp: null,
  });

  const list = data.promotion_list as PromotionItem[] | undefined;
  if (!list) return [];
  return list.flatMap(parsePromotion);
}

// 活动详情
export async function getPromotionDetail(promotionId: number): Promise<StoreInfo[]> {
  const data = await postRpc("Silkworm", "SilkwormService.GetStorePromotionDetail", {
    promotion_id: promotionId,
    silk_id: authConfig.silkId ?? 0,
  });

  const detail = data.promotion_detail as PromotionItem | undefined;
  if (!detail) return [];
  return parsePromotion(detail);
}

// 抢单
export async function grabOrder(
  promotionId: number,
  lat: number,
  lng: number,
  storePlatform = 1,
  cityCode?: number,
  authOverride?: AuthOverride,
): Promise<GrabOrderResult> {
  try {
    const auth = authOverride ?? authConfig;
    const effectiveCityCode = cityCode ?? auth.cityCode ?? 0;
    const data = await postRpc("Silkworm", "SilkwormService.GrabPromotionQuota", {
      latitude: lat,
      redpack_id: 200846920, // bonus redpack, hardcoded from capture
      city_code: effectiveCityCode,
      store_platform: storePlatform,
      longitude: lng,
      if_advance_order: false,
      promotion_id: promotionId,
      silk_id: auth.silkId ?? 0,
    }, "android", effectiveCityCode, authOverride);

    const promotionOrderId = Number(data.promotion_order_id);
    if (!Number.isInteger(promotionOrderId) || promotionOrderId <= 0) {
      return {
        success: false,
        code: "GRAB_OUTCOME_UNKNOWN",
        outcomeUnknown: true,
        message: "抢单结果无法确认，已停止自动重试；请先查询最近订单",
        promotionId,
        rawResponse: data,
      };
    }

    const redpackError = typeof data.redpack_error_msg === "string"
      && data.redpack_error_msg.trim().length > 0
      ? data.redpack_error_msg.trim()
      : undefined;
    const timeout = typeof data.timeout === "number"
      ? data.timeout
      : Number(data.timeout) || undefined;

    return {
      success: true,
      message: redpackError
        ? `抢单成功，但红包不可用：${redpackError}`
        : "抢单成功，请按服务端截止时间完成外卖订单",
      promotionId,
      orderId: String(promotionOrderId),
      promotionOrderId,
      timeout,
      warning: redpackError,
      redpackError,
      rawResponse: data,
    };
  } catch (e) {
    const definitelyRejected = isDefinitelyRejectedGrab(e);
    return {
      success: false,
      code: definitelyRejected ? "UPSTREAM_ERROR" : "GRAB_OUTCOME_UNKNOWN",
      outcomeUnknown: !definitelyRejected,
      message: definitelyRejected
        ? "抢单请求被上游明确拒绝"
        : "抢单结果无法确认，已停止自动重试；请先查询最近订单",
      promotionId,
    };
  }
}

function isDefinitelyRejectedGrab(error: unknown): boolean {
  if (!(error instanceof XiaoCanRpcError)) return false;
  if (error.kind === "rpc") return true;
  return error.kind === "http"
    && error.httpStatus !== undefined
    && error.httpStatus >= 400
    && error.httpStatus < 500
    && error.httpStatus !== 408;
}

export interface PromotionOrderQuery {
  /** 99 means all statuses in the upstream RPC. */
  orderStatus?: number;
  limit?: number;
  offset?: number;
  authOverride?: AuthOverride;
}

function recordValue(value: unknown): Record<string, unknown> | undefined {
  return value !== null && typeof value === "object"
    ? value as Record<string, unknown>
    : undefined;
}

function numberValue(value: unknown): number | undefined {
  const number = typeof value === "number"
    ? value
    : (typeof value === "string" && value.trim() !== "" ? Number(value) : NaN);
  return Number.isFinite(number) ? number : undefined;
}

function positiveInteger(value: unknown): number | undefined {
  const number = numberValue(value);
  return number !== undefined && Number.isInteger(number) && number > 0 ? number : undefined;
}

function centsToYuan(value: unknown): number | undefined {
  const number = numberValue(value);
  return number === undefined ? undefined : Math.round(number) / 100;
}

function boundedString(value: unknown, maxLength = 256): string | undefined {
  if (typeof value !== "string") return undefined;
  const trimmed = value.trim();
  return trimmed ? trimmed.slice(0, maxLength) : undefined;
}

function normalizeCreateTime(value: unknown): { seconds?: number; iso?: string } {
  const raw = numberValue(value);
  if (raw === undefined || raw <= 0) return {};
  // The RPC normally returns Unix seconds, but tolerate millisecond payloads
  // without exposing the original nested order object.
  const seconds = raw > 10_000_000_000 ? raw / 1000 : raw;
  const date = new Date(seconds * 1000);
  if (Number.isNaN(date.getTime())) return {};
  return { seconds, iso: date.toISOString() };
}

/**
 * Convert one upstream order into the intentionally small bridge projection.
 * Invalid rows are omitted rather than returning a misleading id of zero.
 */
export function projectPromotionOrder(order: PromotionOrder): PromotionOrderSummary | null {
  const raw = recordValue(order);
  if (!raw) return null;

  const promotionOrderId = positiveInteger(
    raw.promotion_order_id ?? raw.promotionOrderId ?? raw.id,
  );
  if (promotionOrderId === undefined) return null;

  const storePromotion = recordValue(raw.store_promotion ?? raw.storePromotion);
  const store = recordValue(storePromotion?.store);
  const promotion = recordValue(storePromotion?.promotion);
  const orderIdStr = boundedString(
    raw.order_id_str ?? raw.orderIdStr ?? raw.order_id,
  ) ?? String(promotionOrderId);
  const storeName = boundedString(
    store?.name
      ?? raw.store_name
      ?? raw.storeName
      ?? raw.merchant_name
      ?? promotion?.name,
  ) ?? "未知";
  const created = normalizeCreateTime(
    raw.order_time ?? raw.create_time ?? raw.createTime ?? raw.created_at,
  );
  const promotionId = positiveInteger(
    promotion?.id ?? promotion?.promotion_id ?? raw.promotion_id ?? raw.promotionId,
  );
  const platform = positiveInteger(
    raw.store_platform
      ?? promotion?.pay_platform
      ?? recordValue(promotion?.register_demand)?.platform
      ?? raw.platform,
  );
  const status = numberValue(raw.order_status ?? raw.status);
  // Newer RPC payloads identify these values explicitly as integer cents;
  // preserve legacy generic fields as-is because older captures did not
  // document their unit.
  const orderAmount = raw.store_platform_order_money !== undefined
    ? centsToYuan(raw.store_platform_order_money)
    : numberValue(raw.order_amount ?? raw.orderAmount);
  const cashbackAmount = raw.user_rebate !== undefined
    ? centsToYuan(raw.user_rebate)
    : numberValue(raw.cashback_amount ?? raw.cashbackAmount);

  return {
    promotionOrderId,
    orderIdStr,
    storeName,
    ...(status !== undefined ? { status } : {}),
    ...(created.seconds !== undefined ? { createTime: created.seconds } : {}),
    ...(created.iso ? { createdAt: created.iso } : {}),
    ...(orderAmount !== undefined ? { orderAmount } : {}),
    ...(cashbackAmount !== undefined ? { cashbackAmount } : {}),
    ...(promotionId !== undefined ? { promotionId } : {}),
    ...(platform !== undefined && platform <= 3 ? { platform } : {}),
  };
}

export function projectPromotionOrders(orders: PromotionOrder[]): PromotionOrderSummary[] {
  return orders.map(projectPromotionOrder).filter(
    (order): order is PromotionOrderSummary => order !== null,
  );
}

// 已抢到的订单列表。The numeric signature is retained for the MCP tool;
// the options form is used by the authenticated HTTP bridge.
export async function getPromotionOrders(
  query: number | PromotionOrderQuery = 99,
  legacyLimit = 20,
  legacyAuthOverride?: AuthOverride,
): Promise<PromotionOrder[]> {
  const options: PromotionOrderQuery = typeof query === "number"
    ? { orderStatus: query, limit: legacyLimit, authOverride: legacyAuthOverride }
    : query;
  const orderStatus = Number.isInteger(options.orderStatus) ? options.orderStatus : 99;
  const limit = Math.min(100, Math.max(1, Number.isInteger(options.limit) ? options.limit as number : 20));
  const offset = Math.max(0, Number.isInteger(options.offset) ? options.offset as number : 0);
  const auth = options.authOverride ?? authConfig;
  const cityCode = options.authOverride?.cityCode;
  const data = await postRpc(
    "Silkworm",
    "SilkwormService.GetPromotionOrderList",
    {
      silk_id: auth.silkId ?? 0,
      order_status: orderStatus,
      offset,
      number: limit,
    },
    "android",
    cityCode,
    options.authOverride,
  );

  if (!Array.isArray(data.order_list)) {
    throw new XiaoCanRpcError(
      "XiaoCan order response is missing order_list",
      "invalid_response",
    );
  }
  return data.order_list as PromotionOrder[];
}

// 用户信息
export async function getUserInfo(): Promise<UserInfo | null> {
  const data = await postRpc("Silkworm", "SilkwormService.GetClientUserInfo", {
    silk_id: authConfig.silkId ?? 0,
    if_need_notify_status: false,
    if_need_subscribe: false,
  });

  return (data.user_info as UserInfo) ?? null;
}

// 地址搜索
export async function searchAddress(
  keyword: string,
  region = "上海市",
  pageSize = 20
): Promise<AddressVO[]> {
  const data = await postRpc("SilkwormLbs", "SilkwormLbsService.Suggestion", {
    keyword,
    page: 1,
    page_size: pageSize,
    region,
    location: "0.0,0.0",
  });

  const raw = data.result as string;
  if (!raw) return [];

  try {
    const items = JSON.parse(raw) as Record<string, unknown>[];
    return items.map((item) => {
      const loc = item.location as { lat: number; lng: number } | undefined;
      return {
        id: (item.id as string) ?? "",
        title: (item.title as string) ?? "",
        address: (item.address as string) ?? "",
        latitude: loc?.lat ?? 0,
        longitude: loc?.lng ?? 0,
        adcode: (item.adcode as number) ?? 0,
        province: (item.province as string) ?? "",
        city: (item.city as string) ?? "",
        district: (item.district as string) ?? "",
      };
    });
  } catch {
    return [];
  }
}

// 提交订单返现
export async function submitOrder(params: {
  promotionOrderId: number;
  reviewText?: string;
  imageUrls?: string[];
}): Promise<{ success: boolean; message: string; rawResponse?: unknown }> {
  try {
    const data = await postRpc("Silkworm", "SilkwormService.ReviewPromotionOrder", {
      promotion_order_id: params.promotionOrderId,
      review_content: params.reviewText ?? "",
      images: params.imageUrls ?? [],
      silk_id: authConfig.silkId ?? 0,
    });

    return {
      success: true,
      message: "订单已提交，等待审核返现",
      rawResponse: data,
    };
  } catch (e) {
    return {
      success: false,
      message: `提交失败: ${e instanceof Error ? e.message : String(e)}`,
    };
  }
}
