// ============================================================
// XiaoCan API type definitions — based on real captured traffic
// ============================================================

// --- Auth config (persisted) ---

export interface AuthData {
  token: string;         // X-Sivir JWT
  userId: number;        // X-Vayne
  silkId: number;        // x-Teemo
  cityCode: number;      // default city code
  updatedAt: string;
}

/**
 * Credentials supplied for one RPC call.
 *
 * This deliberately omits `updatedAt`: bridge callers should be able to
 * provide an immutable request-scoped credential set without pretending to
 * own the persisted AuthStore record.
 */
export interface AuthOverride {
  readonly token: string;
  readonly userId: number;
  readonly silkId: number;
  readonly cityCode?: number;
}

// --- RPC response ---

export interface RpcStatus {
  code: number;
  msg?: string;
}

export interface RpcEnvelope<T = unknown> {
  status: RpcStatus;
  [key: string]: unknown;
}

// --- Store / Promotion ---

export interface StoreBrief {
  store_id: number;
  name: string;
  longitude?: number;
  latitude?: number;
  icon: string;
  opening_hours?: string;
  store_platform?: number;
  address?: string;
  location?: {
    lat: number;
    lng: number;
  };
  business_time?: BusinessTime[] | null;
  address_detail?: string;
}

export interface BusinessTime {
  start_time: number;
  end_time: number;
  is_cross?: number;
}

export interface RegisterDemand {
  platform?: number;
  demand_type?: number;
  content_level?: number;
}

export interface PromotionItem {
  id?: number;
  promotion_id?: number;
  name?: string;
  promotion_type?: number;
  store?: StoreBrief;
  stores?: StoreBrief[];
  icon?: string;
  banners?: string[];
  register_start_time?: number;
  register_end_time?: number;
  begin_hour?: number;
  begin_min?: number;
  end_hour?: number;
  end_min?: number;
  rebate_condition?: number;
  start_time_hour?: number;
  start_time_minute?: number;
  end_time_hour?: number;
  end_time_minute?: number;
  distance?: number | string;
  meituan_status?: PlatformStatus | number;
  eleme_status?: PlatformStatus | number;
  meituan_left_number?: number;
  meituan_order_money?: number;
  meituan_user_rebate?: number;
  eleme_left_number?: number;
  eleme_order_money?: number;
  eleme_user_rebate?: number;
  tp_promotion?: ThirdPartyStatus;
  num_extra_reward?: number;
  extra_reward_amount?: number;
  rebate_order_num?: number;
  left_order_num?: number;
  available_quota?: number;
  original_price?: number;
  pay_price?: number;
  rebate_price?: number;
  max_rebate_price?: number;
  pay_platform?: number;
  register_demand?: RegisterDemand;
}

export interface PlatformStatus {
  status?: number;
  stock?: number;
  price?: number;
  rebate?: number;
}

export interface ThirdPartyStatus {
  status?: number;
  tp_status?: number;
  stock?: number;
  price?: number;
  rebate?: number;
  tp_left_number?: number;
  tp_order_money?: number;
  tp_user_rebate?: number;
}

export interface StoreInfo {
  source?: "legacy" | "explore";
  name: string;
  activityName?: string;
  storeId: number;
  uniqId?: string;
  promotionId: number;
  type: number;          // 1=美团 2=饿了么 3=京东
  startTime: string;
  endTime: string;
  openHours: string;
  leftNumber?: number;
  distance?: number;
  price?: number;         // 满多少 (元)
  originalPrice?: number;
  payPrice?: number;
  rebatePrice?: number;   // 返多少 (元)
  rebateRatio?: number;
  rebateMax?: number;
  rebateCondition?: number; // 99=无需评价 2=图文评价
  icon: string;
  latitude?: number;
  longitude?: number;
  address?: string;
  demandType?: number;
  contentLevel?: number;
  registerStartTime?: number;
  registerEndTime?: number;
}

// --- Promotion Order ---

export interface PromotionOrder {
  promotion_order_id: number;
  order_id_str: string;
  order_status?: number;
  auth_order_status?: number;
  union_order_status?: number;
  order_type?: number;
  order_time?: number;
  timeout_time?: number;
  expected_cashback_time?: number;
  store_platform?: number;
  /** Upstream integer cents. */
  store_platform_order_money?: number;
  /** Upstream integer cents. */
  user_rebate?: number;
  platform_order_id?: string;
  /** Upstream returns this field as a yuan decimal. */
  platform_order_total_price?: number;
  /** Percentage scaled by 100 (for example 3500 = 35%). */
  ratio?: number;
  /** Upstream integer cents. */
  max_commission?: number;
  if_mt_fan?: boolean;
  vip_points?: Array<{ score: number; plus_score: number }>;
  status?: number;
  store_promotion?: {
    store?: StoreBrief;
    promotion?: PromotionItem;
  };
  create_time?: number;
  order_amount?: number;
  cashback_amount?: number;
}

/**
 * Safe projection returned by the internal orders bridge.
 *
 * Keep this type deliberately flat. The upstream order object can contain
 * request/auth metadata and nested fields that are not part of the Java or
 * browser contract, so callers must never serialize `PromotionOrder` itself.
 */
export interface PromotionOrderSummary {
  promotionOrderId: number;
  orderIdStr: string;
  storeName: string;
  status?: number;
  /** Original upstream timestamp in seconds when available. */
  createTime?: number;
  /** ISO-8601 representation of createTime. */
  createdAt?: string;
  orderAmount?: number;
  cashbackAmount?: number;
  promotionId?: number;
  platform?: number;
}

// --- User Info ---

export interface UserInfo {
  silk_id: number;
  nickname: string;
  avatar: string;
  phone: string;
  real_name?: string;
  silk: number;
  withdrawing: number;
  withdraw_total: number;
  completed_number: number;
  register_time: number;
  invite_user_number: number;
  status: number;
}

// --- Address ---

export interface AddressVO {
  id: string;
  title: string;
  address: string;
  latitude: number;
  longitude: number;
  adcode: number;
  province: string;
  city: string;
  district: string;
}

// --- Grab order ---

export interface GrabOrderResult {
  success: boolean;
  message: string;
  promotionId: number;
  /** Stable public error code used by the Java scheduler. */
  code?: string;
  /** The RPC may have created an order even though no response was received. */
  outcomeUnknown?: boolean;
  orderId?: string;
  promotionOrderId?: number;
  timeout?: number;
  /** Non-fatal upstream warning (for example an expired bonus redpack). */
  warning?: string;
  redpackError?: string;
  rawResponse?: unknown;
}

// --- Mappings ---

export const PlatformType: Record<number, string> = {
  1: "美团",
  2: "饿了么",
  3: "京东",
};

export const RebateCondition: Record<number, string> = {
  99: "无需评价",
  2: "图文评价",
};

// --- Common city codes ---

export const CityCodes: Record<string, number> = {
  "上海": 310100, "北京": 110100, "广州": 440100, "深圳": 440300,
  "杭州": 330100, "成都": 510100, "武汉": 420100, "南京": 320100,
  "苏州": 320500, "重庆": 500000, "西安": 610100, "长沙": 430100,
};
