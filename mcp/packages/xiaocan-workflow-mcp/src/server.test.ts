import assert from "node:assert/strict";
import test from "node:test";
import type { Request } from "express";
import {
  bridgeOrdersSchema,
  bridgeFingerprint,
  executeBridgeGrab,
  executeBridgeOrders,
  isBridgeAuthorized,
  isXiaoCanAuthFailure,
  pruneExpiredBridgeResponses,
  type CachedBridgeResponse,
  type BridgeInput,
} from "./server.js";
import { XiaoCanRpcError, type PromotionOrderQuery } from "./api-client.js";
import type { PromotionOrder, PromotionOrderSummary } from "./api-types.js";

function bridgeInput(overrides: Partial<BridgeInput> = {}): BridgeInput {
  return {
    requestId: "monitor-42:123:2:run-1",
    accountId: 7,
    promotionId: 123,
    lat: 30.676992,
    lng: 103.885092,
    storePlatform: 2,
    cityCode: 510115,
    auth: {
      token: "token-one",
      userId: 7007,
      silkId: 77007,
      cityCode: 510115,
    },
    ...overrides,
  };
}

function requestWithToken(token?: string): Request {
  return {
    header: (name: string) => name.toLowerCase() === "x-bridge-token" ? token : undefined,
  } as Request;
}

test("successful request identity ignores mutable location and token values", () => {
  const original = bridgeInput();
  const moved = bridgeInput({
    lat: 30.6771,
    lng: 103.8853,
    cityCode: 510100,
    auth: {
      token: "refreshed-token",
      userId: 7007,
      silkId: 77007,
      cityCode: 510100,
    },
  });

  assert.equal(bridgeFingerprint(original), bridgeFingerprint(moved));
});

test("request identity still changes for a different target or account", () => {
  const original = bridgeInput();
  assert.notEqual(
    bridgeFingerprint(original),
    bridgeFingerprint(bridgeInput({ promotionId: 124 })),
  );
  assert.notEqual(
    bridgeFingerprint(original),
    bridgeFingerprint(bridgeInput({
      auth: {
        token: "token-two",
        userId: 8008,
        silkId: 88008,
        cityCode: 510115,
      },
    })),
  );
});

test("non-loopback HTTP endpoints require the configured bridge token", () => {
  const previousHost = process.env.MCP_HOST;
  const previousToken = process.env.XIAOCAN_MCP_BRIDGE_TOKEN;
  try {
    process.env.MCP_HOST = "0.0.0.0";
    process.env.XIAOCAN_MCP_BRIDGE_TOKEN = "audit-secret";
    assert.equal(isBridgeAuthorized(requestWithToken()), false);
    assert.equal(isBridgeAuthorized(requestWithToken("wrong")), false);
    assert.equal(isBridgeAuthorized(requestWithToken("audit-secret")), true);
  } finally {
    if (previousHost === undefined) delete process.env.MCP_HOST;
    else process.env.MCP_HOST = previousHost;
    if (previousToken === undefined) delete process.env.XIAOCAN_MCP_BRIDGE_TOKEN;
    else process.env.XIAOCAN_MCP_BRIDGE_TOKEN = previousToken;
  }
});

test("orders bridge applies bounded defaults and rejects oversized requests", () => {
  const parsed = bridgeOrdersSchema.parse({});
  assert.deepEqual(parsed, {
    orderStatus: 99,
    limit: 20,
    offset: 0,
  });
  assert.throws(
    () => bridgeOrdersSchema.parse({ limit: 101 }),
    /100/,
  );
  assert.throws(
    () => bridgeOrdersSchema.parse({ auth: { token: "secret", userId: 1, silkId: 2 }, token: "leak" }),
    /unrecognized key/i,
  );
});

test("orders bridge fails closed without credentials and does not call upstream", async () => {
  let called = false;
  const result = await executeBridgeOrders(
    bridgeOrdersSchema.parse({}),
    null,
    async () => {
      called = true;
      return [];
    },
  );

  assert.equal(called, false);
  assert.equal(result.status, 503);
  assert.deepEqual(result.body.authStatus, {
    configured: false,
    valid: false,
    source: "none",
    reason: "missing_credentials",
  });
  assert.equal(result.body.code, "MCP_AUTH_UNAVAILABLE");
  assert.deepEqual(result.body.orders, []);
});

test("orders bridge sends request credentials and returns only a safe projection", async () => {
  const input = bridgeOrdersSchema.parse({
    accountId: 7,
    orderStatus: 99,
    limit: 5,
    offset: 10,
    auth: {
      token: "secret-token-that-must-not-escape",
      userId: 7007,
      silkId: 77007,
      cityCode: 510115,
    },
  });
  let query: PromotionOrderQuery | undefined;
  let seenAuthToken = "";
  const result = await executeBridgeOrders(input, null, async (request) => {
    query = request;
    seenAuthToken = request.authOverride?.token ?? "";
    return [{
      promotion_order_id: 91001,
      order_id_str: "XC-ORDER-91001",
      status: 2,
      create_time: 1_735_689_600,
      order_amount: 1999,
      cashback_amount: 800,
      store_promotion: {
        store: { store_id: 123, name: "测试店", icon: "ignored" },
        promotion: {
          id: 81001,
          pay_platform: 2,
          name: "活动名",
          // This field proves nested upstream data is not passed through.
          register_demand: { platform: 2, content_level: 2 },
        },
      },
      sensitive_token: "upstream-secret",
    } as unknown as PromotionOrder];
  });

  assert.equal(result.status, 200);
  assert.equal(result.body.success, true);
  assert.equal(result.body.code, "OK");
  assert.equal(result.body.source, "request");
  assert.deepEqual(result.body.authStatus, {
    configured: true,
    valid: true,
    source: "request",
    reason: "upstream_ok",
  });
  assert.equal(seenAuthToken, "secret-token-that-must-not-escape");
  assert.deepEqual(query, {
    orderStatus: 99,
    limit: 5,
    offset: 10,
    authOverride: {
      token: "secret-token-that-must-not-escape",
      userId: 7007,
      silkId: 77007,
      cityCode: 510115,
    },
  });

  const orders = result.body.orders as PromotionOrderSummary[];
  assert.equal(result.body.total, 1);
  assert.deepEqual(orders[0], {
    promotionOrderId: 91001,
    orderIdStr: "XC-ORDER-91001",
    storeName: "测试店",
    status: 2,
    createTime: 1_735_689_600,
    createdAt: "2025-01-01T00:00:00.000Z",
    orderAmount: 1999,
    cashbackAmount: 800,
    promotionId: 81001,
    platform: 2,
  });
  const serialized = JSON.stringify(result.body);
  assert.equal(serialized.includes("secret-token-that-must-not-escape"), false);
  assert.equal(serialized.includes("upstream-secret"), false);
  assert.equal(serialized.includes("sensitive_token"), false);
});

test("orders bridge distinguishes an upstream rejected token from transport failure", async () => {
  const input = bridgeOrdersSchema.parse({
    auth: { token: "expired-token", userId: 7007, silkId: 77007 },
  });
  const result = await executeBridgeOrders(input, null, async () => {
    throw new XiaoCanRpcError("XiaoCan error [40101]: token expired", "rpc", undefined, 40101);
  });

  assert.equal(result.status, 401);
  assert.equal(result.body.code, "XIAOCAN_AUTH_INVALID");
  assert.deepEqual(result.body.authStatus, {
    configured: true,
    valid: false,
    source: "request",
    reason: "upstream_rejected",
  });
  assert.equal(result.body.upstreamCode, 40101);
  assert.equal(JSON.stringify(result.body).includes("expired-token"), false);
  assert.equal(isXiaoCanAuthFailure(new Error("token expired")), false);
  assert.equal(isXiaoCanAuthFailure(new XiaoCanRpcError("WAF", "http", 403)), false);
});

test("orders projection understands the current RPC order field names and units", async () => {
  const input = bridgeOrdersSchema.parse({
    auth: { token: "projection-token", userId: 7007, silkId: 77007 },
  });
  const result = await executeBridgeOrders(input, null, async () => [{
    promotion_order_id: 92001,
    order_id_str: "XC-92001",
    order_status: 3,
    order_time: 1_735_689_600,
    store_platform: 1,
    store_platform_order_money: 1999,
    user_rebate: 800,
    store_promotion: {
      promotion: { name: "当前字段门店/活动" },
    },
  } as PromotionOrder]);

  const order = (result.body.orders as PromotionOrderSummary[])[0];
  assert.equal(order.storeName, "当前字段门店/活动");
  assert.equal(order.status, 3);
  assert.equal(order.platform, 1);
  assert.equal(order.orderAmount, 19.99);
  assert.equal(order.cashbackAmount, 8);
  assert.equal(order.createdAt, "2025-01-01T00:00:00.000Z");
});

test("orders bridge reports unknown validity when the upstream times out", async () => {
  const input = bridgeOrdersSchema.parse({
    auth: { token: "healthy-looking-token", userId: 7007, silkId: 77007 },
  });
  const result = await executeBridgeOrders(input, null, async () => {
    throw new XiaoCanRpcError("timeout", "timeout");
  });

  assert.equal(result.status, 504);
  assert.equal(result.body.code, "XIAOCAN_TIMEOUT");
  assert.deepEqual(result.body.authStatus, {
    configured: true,
    valid: null,
    source: "request",
    reason: "upstream_unavailable",
  });
});

test("grab bridge caches outcome-unknown responses and never exposes arbitrary errors", async () => {
  const input = bridgeInput();
  const fingerprint = bridgeFingerprint(input);
  const result = await executeBridgeGrab(
    input,
    input.auth ?? null,
    fingerprint,
    async () => ({
      success: false,
      promotionId: input.promotionId,
      code: "GRAB_OUTCOME_UNKNOWN",
      outcomeUnknown: true,
      message: "抢单结果无法确认，已停止自动重试；请先查询最近订单",
    }),
  );

  assert.equal(result.status, 502);
  assert.equal(result.cacheable, true);
  assert.equal(result.body.code, "GRAB_OUTCOME_UNKNOWN");
  assert.equal(result.body.outcomeUnknown, true);
  assert.equal(JSON.stringify(result.body).includes(input.auth?.token ?? "token-one"), false);
});

test("grab bridge leaves definitive failures retryable and caches warning successes", async () => {
  const input = bridgeInput();
  const fingerprint = bridgeFingerprint(input);
  const rejected = await executeBridgeGrab(
    input,
    input.auth ?? null,
    fingerprint,
    async () => ({
      success: false,
      promotionId: input.promotionId,
      code: "UPSTREAM_ERROR",
      outcomeUnknown: false,
      message: "抢单请求被上游明确拒绝",
    }),
  );
  assert.equal(rejected.cacheable, false);
  assert.equal(rejected.body.outcomeUnknown, false);

  const created = await executeBridgeGrab(
    input,
    input.auth ?? null,
    fingerprint,
    async () => ({
      success: true,
      promotionId: input.promotionId,
      promotionOrderId: 91001,
      orderId: "91001",
      warning: "红包不可用",
      message: "抢单成功，但红包不可用",
    }),
  );
  assert.equal(created.cacheable, true);
  assert.equal(created.body.promotionOrderId, 91001);
  assert.equal(created.body.warning, "红包不可用");
});

test("expired bridge cache entries are removed eagerly", () => {
  const cache = new Map<string, CachedBridgeResponse>([
    ["expired", { status: 200, body: {}, fingerprint: "a", expiresAt: 99, cacheable: true }],
    ["current", { status: 200, body: {}, fingerprint: "b", expiresAt: 101, cacheable: true }],
  ]);
  assert.equal(pruneExpiredBridgeResponses(cache, 100), 1);
  assert.deepEqual([...cache.keys()], ["current"]);
});
