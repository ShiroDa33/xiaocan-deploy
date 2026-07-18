import { IncomingMessage, ServerResponse } from "http";
import crypto from "crypto";
import express, { Request, Response } from "express";
import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { SSEServerTransport } from "@modelcontextprotocol/sdk/server/sse.js";
import { Transport } from "@modelcontextprotocol/sdk/shared/transport.js";
import { z } from "zod";
import { WorkflowStore } from "./storage.js";
import {
  getNextAction,
  workflowPlatformSchema,
  workflowStatusSchema,
  WorkflowItem,
} from "./types.js";
import { AuthStore } from "./auth.js";
import {
  searchStores,
  searchByKeyword,
  getPromotionDetail,
  grabOrder,
  getPromotionOrders,
  projectPromotionOrders,
  XiaoCanRpcError,
  type PromotionOrderQuery,
  submitOrder,
  searchAddress,
} from "./api-client.js";
import {
  PlatformType,
  RebateCondition,
  type AuthData,
  type AuthOverride,
  type GrabOrderResult,
  type PromotionOrder,
} from "./api-types.js";

export const Logger = {
  log: (...args: unknown[]) => console.log(...args),
  error: (...args: unknown[]) => console.error(...args),
};

// ---- Schemas ----

const dateStringSchema = z.string().trim().refine(
  (v) => v.length === 0 || !Number.isNaN(Date.parse(v)), "日期必须可解析"
);

const createWorkflowSchema = z.object({
  merchantName: z.string().trim().min(1, "商家名不能为空"),
  platform: workflowPlatformSchema.default("other"),
  xiaocanOrderId: z.string().optional(),
  takeawayOrderId: z.string().optional(),
  expectedCashbackAmount: z.number().nonnegative().optional(),
  orderAmount: z.number().nonnegative().optional(),
  deadlineAt: dateStringSchema.optional(),
  screenshots: z.array(z.string().trim().min(1)).default([]),
  notes: z.string().optional(),
});

const listWorkflowsSchema = z.object({ status: workflowStatusSchema.optional() });
const idSchema = z.object({ id: z.string().trim().min(1) });

const updateWorkflowSchema = idSchema.extend({
  merchantName: z.string().trim().min(1).optional(),
  platform: workflowPlatformSchema.optional(),
  xiaocanOrderId: z.string().optional(),
  takeawayOrderId: z.string().optional(),
  expectedCashbackAmount: z.number().nonnegative().optional(),
  orderAmount: z.number().nonnegative().optional(),
  deadlineAt: dateStringSchema.optional(),
  screenshots: z.array(z.string().trim().min(1)).optional(),
  notes: z.string().optional(),
});

const advanceWorkflowSchema = idSchema.extend({
  targetStatus: workflowStatusSchema.optional(),
});

const reviewNotesDraftSchema = z.object({
  workflowId: z.string().trim().min(1).optional(),
  experienceNotes: z.string().trim().min(4, "请提供真实体验内容"),
  positivePoints: z.string().trim().optional(),
  issues: z.string().trim().optional(),
  tone: z.enum(["neutral", "concise", "detailed"]).default("neutral"),
});

// Xiaocan API schemas

const xiaocanLoginSchema = z.object({
  token: z.string().trim().min(1, "X-Sivir token 不能为空"),
  userId: z.number().int().min(1, "userId (X-Vayne) 必填"),
  silkId: z.number().int().min(1, "silkId (x-Teemo) 必填"),
  cityCode: z.number().int().default(310100),
});

const xiaocanSearchStoresSchema = z.object({
  keyword: z.string().trim().optional(),
  lat: z.number().default(() => Number(process.env.XIAOCAN_LAT || 31.2286)),
  lng: z.number().default(() => Number(process.env.XIAOCAN_LNG || 121.4584)),
  pageNum: z.number().int().min(1).default(1),
  pageSize: z.number().int().min(1).max(50).default(20),
});

const xiaocanPromotionDetailSchema = z.object({
  promotionId: z.number().int().min(1),
});

const xiaocanGrabOrderSchema = z.object({
  promotionId: z.number().int().min(1),
  lat: z.number().default(() => Number(process.env.XIAOCAN_LAT || 31.2286)),
  lng: z.number().default(() => Number(process.env.XIAOCAN_LNG || 121.4584)),
  storePlatform: z.number().int().min(1).max(3).default(1),
  cityCode: z.number().int().min(1).optional(),
});

// Small loopback contract used by the Java monitor scheduler. Keep this
// separate from the stateful SSE transport so a scheduler call does not need
// to implement an MCP client/session.
const bridgeAuthSchema = z.object({
  token: z.string().trim().min(1, "auth.token (X-Sivir) 必填"),
  userId: z.number().int().min(1, "auth.userId (X-Vayne) 必须为正整数"),
  silkId: z.number().int().min(1, "auth.silkId (x-Teemo) 必须为正整数"),
  cityCode: z.number().int().min(1, "auth.cityCode 必须为正整数").optional(),
}).strict();

const bridgeGrabOrderSchema = z.object({
  requestId: z.string().trim().min(1).max(128),
  accountId: z.number().int().min(1, "accountId 必须为正整数").optional(),
  promotionId: z.number().int().min(1),
  lat: z.number().finite().min(-90).max(90),
  lng: z.number().finite().min(-180).max(180),
  storePlatform: z.number().int().min(1).max(3),
  cityCode: z.number().int().min(1),
  // Optional for backwards compatibility: when omitted, AuthStore still
  // resolves env/auth.json credentials. When present, these credentials are
  // used only for this request and never written into the global auth cache.
  auth: bridgeAuthSchema.optional(),
});

export type BridgeInput = z.infer<typeof bridgeGrabOrderSchema>;
type BridgeAuth = z.infer<typeof bridgeAuthSchema>;
export type CachedBridgeResponse = {
  status: number;
  body: Record<string, unknown>;
  fingerprint: string;
  expiresAt: number;
  cacheable: boolean;
};
const bridgeResponseCache = new Map<string, CachedBridgeResponse>();
const bridgeInFlight = new Map<string, { fingerprint: string; promise: Promise<CachedBridgeResponse> }>();
// Keep successful and outcome-unknown requests available for the maximum Java
// retry interval (1440 minutes) plus clock and scheduler skew. Definitive
// failures are not cached because they may be retried after the interval.
const BRIDGE_CACHE_TTL_MS = 48 * 60 * 60 * 1000;

const xiaocanSearchAddressSchema = z.object({
  keyword: z.string().trim().min(1),
  region: z.string().default("上海市"),
});

const xiaocanGetOrdersSchema = z.object({
  orderStatus: z.number().int().default(99),
});

/** Request contract for the Java-to-MCP recent-orders bridge. */
export const bridgeOrdersSchema = z.object({
  accountId: z.number().int().min(1, "accountId 必须为正整数").optional(),
  orderStatus: z.number().int().min(0).max(999).default(99),
  limit: z.number().int().min(1).max(100).default(20),
  offset: z.number().int().min(0).max(100_000).default(0),
  // Credentials are accepted only in the JSON body. Never put a token in a
  // query string: web/proxy access logs commonly retain query parameters.
  auth: bridgeAuthSchema.optional(),
}).strict();

export type BridgeOrdersInput = z.infer<typeof bridgeOrdersSchema>;
export type BridgeAuthSource = BridgeAuth | AuthData | null;
export type BridgeOrdersSource = "request" | "fallback" | "none";
export type BridgeOrdersAuthStatus = {
  configured: boolean;
  /** null means the upstream could not be reached, so validity is unknown. */
  valid: boolean | null;
  source: BridgeOrdersSource;
  reason: "upstream_ok" | "missing_credentials" | "upstream_rejected" | "upstream_unavailable";
};
export type BridgeOrdersResponse = {
  status: number;
  body: Record<string, unknown>;
};
export type BridgeOrdersFetcher = (query: PromotionOrderQuery) => Promise<PromotionOrder[]>;

function bridgeOrdersSource(input: BridgeOrdersInput, fallbackAuth: BridgeAuthSource): BridgeOrdersSource {
  if (input.auth) return "request";
  if (fallbackAuth) return "fallback";
  return "none";
}

function bridgeOrdersAuthStatus(
  source: BridgeOrdersSource,
  configured: boolean,
  valid: boolean | null,
  reason: BridgeOrdersAuthStatus["reason"],
): BridgeOrdersAuthStatus {
  return { configured, valid, source, reason };
}

/**
 * Classify only errors that provide credible evidence that the credentials
 * were rejected. Network failures must remain "unknown" so the UI does not
 * tell a user to refresh a healthy token merely because MCP was unavailable.
 */
export function isXiaoCanAuthFailure(error: unknown): boolean {
  if (error instanceof XiaoCanRpcError) {
    // A bare HTTP 403 is also emitted by the gateway WAF and therefore does
    // not prove that the saved Xiaocan token is invalid.
    if (error.httpStatus === 401) return true;
    if (error.rpcCode !== undefined && [401, 403, 40101, 40102, 1001, 1002].includes(error.rpcCode)) {
      return true;
    }
  }
  return false;
}

function bridgeUpstreamMeta(error: unknown): Record<string, unknown> {
  if (!(error instanceof XiaoCanRpcError)) return {};
  return {
    ...(error.httpStatus !== undefined ? { upstreamStatus: error.httpStatus } : {}),
    ...(error.rpcCode !== undefined ? { upstreamCode: error.rpcCode } : {}),
  };
}

function logSafeBridgeError(label: string, error: unknown): void {
  if (error instanceof XiaoCanRpcError) {
    Logger.error(label, {
      kind: error.kind,
      ...(error.httpStatus !== undefined ? { upstreamStatus: error.httpStatus } : {}),
      ...(error.rpcCode !== undefined ? { upstreamCode: error.rpcCode } : {}),
    });
    return;
  }
  // Do not serialize arbitrary Error.message values: an upstream/proxy error
  // could accidentally echo a credential or raw response fragment.
  Logger.error(label, "unexpected_error");
}

export function pruneExpiredBridgeResponses(
  cache: Map<string, CachedBridgeResponse>,
  now = Date.now(),
): number {
  let removed = 0;
  for (const [requestId, entry] of cache) {
    if (entry.expiresAt <= now) {
      cache.delete(requestId);
      removed += 1;
    }
  }
  return removed;
}

/**
 * Execute the recent-orders bridge operation without touching Express. This
 * small boundary is intentionally injectable so tests can provide a mocked
 * API client and prove that no real order endpoint is called.
 */
export async function executeBridgeOrders(
  input: BridgeOrdersInput,
  fallbackAuth: BridgeAuthSource,
  fetchOrders: BridgeOrdersFetcher = (query) => getPromotionOrders(query),
): Promise<BridgeOrdersResponse> {
  const source = bridgeOrdersSource(input, fallbackAuth);
  const auth = input.auth ?? fallbackAuth;
  if (!isUsableAuth(auth)) {
    return {
      status: 503,
      body: {
        success: false,
        code: "MCP_AUTH_UNAVAILABLE",
        message: "MCP 未配置完整的小蚕登录凭据",
        source,
        authStatus: bridgeOrdersAuthStatus(source, false, false, "missing_credentials"),
        total: 0,
        orders: [],
      },
    };
  }

  try {
    const orders = await fetchOrders({
      orderStatus: input.orderStatus,
      limit: input.limit,
      offset: input.offset,
      authOverride: toAuthOverride(auth),
    });
    const projected = projectPromotionOrders(orders);
    return {
      status: 200,
      body: {
        success: true,
        code: "OK",
        source,
        authStatus: bridgeOrdersAuthStatus(source, true, true, "upstream_ok"),
        total: projected.length,
        orders: projected,
      },
    };
  } catch (error) {
    const authFailure = isXiaoCanAuthFailure(error);
    const timeout = error instanceof XiaoCanRpcError && error.kind === "timeout";
    const status = authFailure ? 401 : timeout ? 504 : 502;
    const code = authFailure
      ? "XIAOCAN_AUTH_INVALID"
      : timeout ? "XIAOCAN_TIMEOUT" : "UPSTREAM_ERROR";
    const message = authFailure
      ? "小蚕登录凭据已被上游拒绝，可能已过期，请重新配置 token"
      : timeout
        ? "小蚕订单接口请求超时"
        : "小蚕订单接口暂时不可用，请稍后重试";
    logSafeBridgeError("小蚕订单 bridge 上游失败", error);
    return {
      status,
      body: {
        success: false,
        code,
        message,
        source,
        authStatus: bridgeOrdersAuthStatus(
          source,
          true,
          authFailure ? false : null,
          authFailure ? "upstream_rejected" : "upstream_unavailable",
        ),
        total: 0,
        orders: [],
        ...bridgeUpstreamMeta(error),
      },
    };
  }
}

export type BridgeGrabExecutor = (
  promotionId: number,
  lat: number,
  lng: number,
  storePlatform: number,
  cityCode: number,
  authOverride: AuthOverride,
) => Promise<GrabOrderResult>;

export async function executeBridgeGrab(
  input: BridgeInput,
  auth: BridgeAuthSource,
  fingerprint: string,
  executeGrab: BridgeGrabExecutor = grabOrder,
): Promise<CachedBridgeResponse> {
  if (!isUsableAuth(auth)) {
    return {
      status: 503,
      body: {
        success: false,
        requestId: input.requestId,
        promotionId: input.promotionId,
        code: "MCP_AUTH_UNAVAILABLE",
        message: "MCP 未配置小蚕登录凭据",
      },
      fingerprint,
      expiresAt: 0,
      cacheable: false,
    };
  }

  try {
    const result = await executeGrab(
      input.promotionId,
      input.lat,
      input.lng,
      input.storePlatform,
      input.cityCode,
      toAuthOverride(auth),
    );
    const outcomeUnknown = result.outcomeUnknown === true;
    return {
      status: result.success ? 200 : 502,
      body: {
        success: result.success,
        requestId: input.requestId,
        promotionId: result.promotionId,
        promotionOrderId: result.promotionOrderId,
        orderId: result.orderId,
        timeout: result.timeout,
        warning: result.warning,
        outcomeUnknown,
        code: result.success
          ? undefined
          : (result.code ?? (outcomeUnknown ? "GRAB_OUTCOME_UNKNOWN" : "UPSTREAM_ERROR")),
        message: result.message,
      },
      fingerprint,
      expiresAt: 0,
      cacheable: (result.success && result.promotionOrderId !== undefined) || outcomeUnknown,
    };
  } catch (error) {
    logSafeBridgeError("自动抢单 bridge 失败", error);
    return {
      status: 502,
      body: {
        success: false,
        requestId: input.requestId,
        promotionId: input.promotionId,
        outcomeUnknown: true,
        code: "GRAB_OUTCOME_UNKNOWN",
        message: "抢单结果无法确认，已停止自动重试；请先查询最近订单",
      },
      fingerprint,
      expiresAt: 0,
      cacheable: true,
    };
  }
}

// ---- Server class ----

export class XiaocanWorkflowMcpServer {
  private readonly server: McpServer;
  private transport: Transport | null = null;

  constructor(
    private readonly store = new WorkflowStore(),
    private readonly auth = new AuthStore()
  ) {
    this.server = new McpServer(
      { name: "小蚕霸王餐 MCP", version: "2.0.0" },
      { capabilities: { logging: {}, tools: {} } }
    );
    this.registerWorkflowTools();
    this.registerApiTools();
    // Load saved auth
    this.auth.load();
  }

  startHttp(port: number) {
    const app = express();
    app.get("/mcp", async (req: Request, res: Response) => {
      if (!isBridgeAuthorized(req)) {
        res.status(401).json({ success: false, code: "BRIDGE_UNAUTHORIZED", message: "bridge token 无效" });
        return;
      }
      const t = new SSEServerTransport("/mcp-messages", res as unknown as ServerResponse<IncomingMessage>);
      this.transport = t;
      await this.connect(t);
    });
    app.post("/mcp-messages", async (req: Request, res: Response) => {
      if (!isBridgeAuthorized(req)) {
        res.status(401).json({ success: false, code: "BRIDGE_UNAUTHORIZED", message: "bridge token 无效" });
        return;
      }
      if (!this.transport) { res.status(400).send("SSE未建立"); return; }
      await (this.transport as SSEServerTransport).handlePostMessage(
        req as unknown as IncomingMessage,
        res as unknown as ServerResponse<IncomingMessage>
      );
    });

    // Route-local JSON parsing is intentional: the MCP SSE POST handler above
    // must receive the raw request stream expected by SSEServerTransport.
    app.post(
      "/internal/xiaocan/grab-order",
      express.json({ limit: "16kb" }),
      async (req: Request, res: Response) => {
        if (!isBridgeAuthorized(req)) {
          res.status(401).json({ success: false, code: "BRIDGE_UNAUTHORIZED", message: "bridge token 无效" });
          return;
        }

        try {
          const input = bridgeGrabOrderSchema.parse(req.body);
          // Resolve the account before looking in the idempotency cache. This
          // lets legacy no-auth requests use the current AuthStore account,
          // while explicit per-request credentials remain isolated.
          const auth = input.auth ?? await this.auth.load();
          const fingerprint = bridgeFingerprint(input, auth);
          pruneExpiredBridgeResponses(bridgeResponseCache);
          const cached = bridgeResponseCache.get(input.requestId);
          if (cached && cached.expiresAt > Date.now()) {
            if (cached.fingerprint !== fingerprint) {
              res.status(409).json({ success: false, code: "REQUEST_ID_CONFLICT", message: "requestId 已用于其他抢单参数" });
              return;
            }
            res.status(cached.status).json(cached.body);
            return;
          }
          if (cached) {
            bridgeResponseCache.delete(input.requestId);
          }
          const running = bridgeInFlight.get(input.requestId);
          if (running && running.fingerprint !== fingerprint) {
            res.status(409).json({ success: false, code: "REQUEST_ID_CONFLICT", message: "requestId 已用于其他抢单参数" });
            return;
          }

          const promise = running?.promise ?? this.executeBridgeGrab(input, auth, fingerprint);
          if (!running) {
            bridgeInFlight.set(input.requestId, { fingerprint, promise });
            void promise.finally(() => {
              const current = bridgeInFlight.get(input.requestId);
              if (current?.promise === promise) bridgeInFlight.delete(input.requestId);
            });
          }

          const outcome = await promise;
          if (!running && outcome.cacheable) {
            bridgeResponseCache.set(input.requestId, {
              ...outcome,
              fingerprint,
              expiresAt: Date.now() + BRIDGE_CACHE_TTL_MS,
            });
          }
          res.status(outcome.status).json(outcome.body);
        } catch (error) {
          if (error instanceof z.ZodError) {
            res.status(400).json({
              success: false,
              code: "INVALID_REQUEST",
              message: error.issues.map((issue) => `${issue.path.join(".")}: ${issue.message}`).join("; "),
            });
            return;
          }
          logSafeBridgeError("自动抢单 bridge 失败", error);
          res.status(502).json({
            success: false,
            code: "BRIDGE_ERROR",
            message: "MCP bridge 内部错误",
          });
        }
      },
    );

    // Recent-order reads use a separate route and never share the grab
    // idempotency cache. Every request reaches the upstream list RPC so the
    // Java UI can use it as a credential/expiry health check.
    app.post(
      "/internal/xiaocan/orders",
      express.json({ limit: "16kb" }),
      async (req: Request, res: Response) => {
        if (!isBridgeAuthorized(req)) {
          res.status(401).json({ success: false, code: "BRIDGE_UNAUTHORIZED", message: "bridge token 无效" });
          return;
        }

        try {
          const input = bridgeOrdersSchema.parse(req.body ?? {});
          // Explicit request credentials are isolated and do not touch the
          // process-wide AuthStore. Only legacy fallback requests load it.
          const fallbackAuth = input.auth ? null : await this.auth.load();
          const outcome = await executeBridgeOrders(input, fallbackAuth);
          res.status(outcome.status).json(outcome.body);
        } catch (error) {
          if (error instanceof z.ZodError) {
            res.status(400).json({
              success: false,
              code: "INVALID_REQUEST",
              message: error.issues.map((issue) => `${issue.path.join(".")}: ${issue.message}`).join("; "),
            });
            return;
          }
          logSafeBridgeError("小蚕订单 bridge 失败", error);
          res.status(502).json({
            success: false,
            code: "BRIDGE_ERROR",
            message: "小蚕订单 bridge 暂时不可用",
          });
        }
      },
    );

    return new Promise<this>((resolve, reject) => {
      const host = process.env.MCP_HOST?.trim() || "127.0.0.1";
      try {
        const httpServer = app.listen(port, host);
        httpServer.once("listening", () => {
          Logger.log(`小蚕 MCP 已启动 ${host}:${port}`);
          resolve(this);
        });
        httpServer.once("error", (error) => {
          reject(error);
        });
      } catch (error) {
        reject(error);
      }
    });
  }

  // ---- Workflow tools ----

  private registerWorkflowTools() {
    this.server.tool("create-workflow", "创建本地流程记录", createWorkflowSchema.shape, async (params) => {
      try { return jsonContent(await this.store.create(createWorkflowSchema.parse(params))); }
      catch (e) { return errorContent(e); }
    });

    this.server.tool("list-workflows", "列出本地流程记录", listWorkflowsSchema.shape, async (params) => {
      try { return jsonContent({ workflows: await this.store.list(listWorkflowsSchema.parse(params ?? {}).status) }); }
      catch (e) { return errorContent(e); }
    });

    this.server.tool("get-workflow", "按id查看流程记录", idSchema.shape, async (params) => {
      try {
        const item = await this.store.get(idSchema.parse(params).id);
        return item ? jsonContent(item) : errorContent("未找到");
      } catch (e) { return errorContent(e); }
    });

    this.server.tool("update-workflow", "更新流程字段", updateWorkflowSchema.shape, async (params) => {
      try {
        const { id, ...updates } = updateWorkflowSchema.parse(params);
        if (Object.keys(updates).length === 0) return errorContent("至少提供一个字段");
        const item = await this.store.update(id, updates);
        return item ? jsonContent(item) : errorContent("未找到: " + id);
      } catch (e) { return errorContent(e); }
    });

    this.server.tool("advance-workflow", "推进流程状态", advanceWorkflowSchema.shape, async (params) => {
      try {
        const { id, targetStatus } = advanceWorkflowSchema.parse(params);
        const item = await this.store.advance(id, targetStatus);
        return item ? jsonContent({ workflow: item, nextAction: getNextAction(item) }) : errorContent("未找到: " + id);
      } catch (e) { return errorContent(e); }
    });

    this.server.tool("next-action", "查看下一步建议", idSchema.shape, async (params) => {
      try {
        const item = await this.store.get(idSchema.parse(params).id);
        return item ? jsonContent({ id: item.id, status: item.status, nextAction: getNextAction(item) }) : errorContent("未找到");
      } catch (e) { return errorContent(e); }
    });

    this.server.tool("review-notes-draft", "生成评价草稿", reviewNotesDraftSchema.shape, async (params) => {
      try {
        const input = reviewNotesDraftSchema.parse(params);
        const wf = input.workflowId ? await this.store.get(input.workflowId) : null;
        if (input.workflowId && !wf) return errorContent("未找到: " + input.workflowId);
        return jsonContent(buildReviewDraft(input, wf));
      } catch (e) { return errorContent(e); }
    });
  }

  // ---- Xiaocan API tools ----

  private registerApiTools() {
    this.server.tool(
      "xiaocan-login",
      "设置小蚕登录凭据。需要从抓包数据中获取 token(X-Sivir)、userId(X-Vayne)、silkId(x-Teemo)",
      xiaocanLoginSchema.shape,
      async (params) => {
        try {
          const input = xiaocanLoginSchema.parse(params);
          await this.auth.save({
            token: input.token,
            userId: input.userId,
            silkId: input.silkId,
            cityCode: input.cityCode,
            updatedAt: new Date().toISOString(),
          });
          return jsonContent({ message: "登录凭据已保存", silkId: input.silkId });
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-login-status",
      "查看当前小蚕登录状态",
      {} as z.ZodRawShape,
      async () => {
        try {
          const loggedIn = await this.auth.isLoggedIn();
          if (!loggedIn) return jsonContent({ loggedIn: false, message: "未登录，请用 xiaocan-login 设置凭据" });
          const auth = await this.auth.load();
          return jsonContent({
            loggedIn: true,
            userId: auth?.userId,
            silkId: auth?.silkId,
            cityCode: auth?.cityCode,
          });
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-search-stores",
      "搜索小蚕可抢单店铺。可传关键词搜索，或按坐标浏览附近店铺。返回店名/距离/返现金额/名额/评价要求/活动时间",
      xiaocanSearchStoresSchema.shape,
      async (params) => {
        try {
          const input = xiaocanSearchStoresSchema.parse(params);

          let stores;
          if (input.keyword) {
            stores = await searchByKeyword(input.keyword, input.lat, input.lng);
          } else {
            stores = await searchStores({ lat: input.lat, lng: input.lng, pageNum: input.pageNum, pageSize: input.pageSize });
          }

          const formatted = stores.map((s) => ({
            name: s.name,
            storeId: s.storeId,
            promotionId: s.promotionId,
            platform: PlatformType[s.type] ?? `未知(${s.type})`,
            distance: formatDistance(s.distance),
            minOrder: `${s.price}元`,
            cashback: `${s.rebatePrice}元`,
            remaining: s.leftNumber,
            review: formatRebateCondition(s.rebateCondition),
            time: `${s.startTime}-${s.endTime}`,
            hours: s.openHours,
            address: s.address ?? "",
            icon: s.icon,
          }));

          return jsonContent({
            total: stores.length,
            stores: formatted,
            tip: "记下 promotionId，用 xiaocan-get-promotion-detail 查看详情，确认后用 xiaocan-grab-order 抢单",
          });
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-get-promotion-detail",
      "查看活动详情",
      xiaocanPromotionDetailSchema.shape,
      async (params) => {
        try {
          const { promotionId } = xiaocanPromotionDetailSchema.parse(params);
          const details = await getPromotionDetail(promotionId);
          if (details.length === 0) return errorContent(`未找到: ${promotionId}`);

          const formatted = details.map((d) => ({
            name: d.name,
            storeId: d.storeId,
            promotionId: d.promotionId,
            platform: PlatformType[d.type] ?? `未知(${d.type})`,
            distance: formatDistance(d.distance),
            minOrder: `${d.price}元`,
            cashback: `${d.rebatePrice}元`,
            remaining: d.leftNumber,
            review: formatRebateCondition(d.rebateCondition),
            time: `${d.startTime}-${d.endTime}`,
            hours: d.openHours,
            icon: d.icon,
          }));

          return jsonContent({ promotion: formatted, tip: "确认后使用 xiaocan-grab-order 抢单" });
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-grab-order",
      "在小蚕霸王餐抢单。传入 promotionId 即可抢单",
      xiaocanGrabOrderSchema.shape,
      async (params) => {
        try {
          const auth = await this.auth.load();
          if (!auth?.token || !auth.userId || !auth.silkId) {
            return errorContent("未配置小蚕登录凭据，请先使用 xiaocan-login 或设置 MCP 环境变量");
          }
          const input = xiaocanGrabOrderSchema.parse(params);
          const result = await grabOrder(
            input.promotionId,
            input.lat,
            input.lng,
            input.storePlatform,
            input.cityCode,
          );

          if (!result.success) return errorContent(result.message);

          return jsonContent({
            ...result,
            tip: "抢单成功！请尽快在外卖平台下单，然后用 create-workflow 创建本地跟踪记录",
          });
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-get-orders",
      "获取已抢到的返现订单列表",
      xiaocanGetOrdersSchema.shape,
      async (params) => {
        try {
          const { orderStatus } = xiaocanGetOrdersSchema.parse(params);
          const orders = await getPromotionOrders(orderStatus);

          const formatted = orders.map((o) => ({
            orderId: o.promotion_order_id,
            orderIdStr: o.order_id_str,
            storeName: o.store_promotion?.store?.name ?? "未知",
            status: o.status,
            createTime: o.create_time ? new Date(o.create_time * 1000).toISOString() : "",
          }));

          return jsonContent({ total: orders.length, orders: formatted });
        } catch (e) { return errorContent(e); }
      }
    );

    const xiaocanSubmitOrderSchema = z.object({
      promotionOrderId: z.number().int().min(1, "promotionOrderId 必填（从抢单结果或订单列表获取）"),
      reviewText: z.string().optional(),
      imageUrls: z.array(z.string()).default([]),
    });

    this.server.tool(
      "xiaocan-submit-order",
      "提交订单返现。传入 promotionOrderId、好评文字和截图链接。注意：RPC 来自 APK 反编译的 ReviewPromotionOrder，需抓包验证参数",
      xiaocanSubmitOrderSchema.shape,
      async (params) => {
        try {
          const input = xiaocanSubmitOrderSchema.parse(params);
          const result = await submitOrder({
            promotionOrderId: input.promotionOrderId,
            reviewText: input.reviewText,
            imageUrls: input.imageUrls,
          });

          return result.success
            ? jsonContent(result)
            : errorContent(result.message);
        } catch (e) { return errorContent(e); }
      }
    );

    this.server.tool(
      "xiaocan-search-address",
      "搜索地址获取坐标和城市代码",
      xiaocanSearchAddressSchema.shape,
      async (params) => {
        try {
          const { keyword, region } = xiaocanSearchAddressSchema.parse(params);
          const addrs = await searchAddress(keyword, region);

          return jsonContent({
            keyword,
            addresses: addrs.map((a) => ({
              title: a.title,
              address: a.address,
              lat: a.latitude,
              lng: a.longitude,
              cityCode: a.adcode,
              district: a.district,
            })),
          });
        } catch (e) { return errorContent(e); }
      }
    );
  }

  private async connect(transport: Transport): Promise<void> {
    await this.server.connect(transport);
    Logger.log = (...args: unknown[]) => {
      this.server.server.sendLoggingMessage({ level: "info", data: args });
      console.log(...args);
    };
    Logger.error = (...args: unknown[]) => {
      this.server.server.sendLoggingMessage({ level: "error", data: args });
      console.error(...args);
    };
    Logger.log("小蚕 MCP 已连接");
  }

  private async executeBridgeGrab(
    input: BridgeInput,
    auth: BridgeAuthSource,
    fingerprint: string,
  ): Promise<CachedBridgeResponse> {
    return executeBridgeGrab(input, auth, fingerprint);
  }
}

export function isUsableAuth(auth: BridgeAuthSource): auth is BridgeAuth | AuthData {
  return Boolean(
    auth
    && typeof auth.token === "string"
    && auth.token.trim().length > 0
    && Number.isInteger(auth.userId)
    && auth.userId > 0
    && Number.isInteger(auth.silkId)
    && auth.silkId > 0
    && (auth.cityCode === undefined || (Number.isInteger(auth.cityCode) && auth.cityCode > 0))
  );
}

export function toAuthOverride(auth: BridgeAuth | AuthData): AuthOverride {
  return {
    token: auth.token.trim(),
    userId: auth.userId,
    silkId: auth.silkId,
    cityCode: auth.cityCode,
  };
}

export function bridgeFingerprint(input: BridgeInput, auth?: BridgeAuthSource): string {
  const account = input.auth ?? auth;
  return JSON.stringify({
    accountId: input.accountId ?? null,
    promotionId: input.promotionId,
    storePlatform: input.storePlatform,
    // Include only stable account identity. Never put the JWT into cache keys,
    // logs, or response metadata. Coordinates and city are deliberately not
    // part of this fingerprint: the Java monitor keeps one requestId stable
    // while recovering an externally-created order, and a location update
    // must not turn that recovery into a second real grab or a permanent 409.
    account: {
      userId: account?.userId ?? null,
      silkId: account?.silkId ?? null,
    },
  });
}

export function isBridgeAuthorized(req: Request): boolean {
  const expected = process.env.XIAOCAN_MCP_BRIDGE_TOKEN?.trim();
  if (!expected) {
    // An unprotected bridge is acceptable only while the server is explicitly
    // bound to loopback. Deployments binding 0.0.0.0/another interface must
    // configure a token.
    const host = process.env.MCP_HOST?.trim() || "127.0.0.1";
    return host === "127.0.0.1" || host === "localhost" || host === "::1";
  }

  const actual = req.header("X-Bridge-Token") ?? "";
  const expectedBytes = Buffer.from(expected);
  const actualBytes = Buffer.from(actual);
  return actualBytes.length === expectedBytes.length
    && crypto.timingSafeEqual(actualBytes, expectedBytes);
}

function formatDistance(distance?: number): string {
  const value = Number.isFinite(distance) ? (distance as number) : 0;
  return value < 1000 ? `${value}m` : `${(value / 1000).toFixed(1)}km`;
}

function formatRebateCondition(condition?: number): string {
  const value = condition ?? 0;
  return RebateCondition[value] ?? `条件${value}`;
}

function jsonContent(data: unknown) {
  return { content: [{ type: "text" as const, text: JSON.stringify(data, null, 2) }] };
}

function errorContent(error: unknown) {
  const msg = formatError(error);
  Logger.error(msg);
  return { isError: true, content: [{ type: "text" as const, text: msg }] };
}

function formatError(error: unknown): string {
  if (error instanceof z.ZodError) {
    return error.issues.map((i) => `${i.path.join(".")}: ${i.message}`).join("; ");
  }
  return error instanceof Error ? error.message : String(error);
}

function buildReviewDraft(
  input: z.infer<typeof reviewNotesDraftSchema>,
  workflow: WorkflowItem | null
) {
  const toneLabel = { neutral: "中性", concise: "简洁", detailed: "详细" }[input.tone];
  const draftLines = [
    workflow ? `这次在 ${workflow.merchantName} 的实际体验如下。` : "这次用餐的实际体验如下。",
    `体验记录：${input.experienceNotes}`,
    input.positivePoints ? `优点：${input.positivePoints}` : undefined,
    input.issues ? `问题：${input.issues}` : undefined,
  ].filter(Boolean);

  return {
    context: workflow ? `商家：${workflow.merchantName}；平台：${workflow.platform}` : "未关联",
    tone: toneLabel,
    reminder: "请基于真实体验修改，本工具不自动发布评价。",
    draft: draftLines.join("\n"),
  };
}
