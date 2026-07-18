import assert from "node:assert/strict";
import test from "node:test";
import {
  grabOrder,
  getPromotionOrders,
  XiaoCanRpcError,
} from "./api-client.js";

test("getPromotionOrders uses request-scoped auth and pagination without mutating global fetch state", async () => {
  const previousFetch = globalThis.fetch;
  const requestAuth = {
    token: "request-only-token",
    userId: 7007,
    silkId: 77007,
    cityCode: 510115,
  } as const;
  let seenHeaders: Headers | undefined;
  let seenBody: Record<string, unknown> | undefined;

  globalThis.fetch = async (_input, init) => {
    seenHeaders = new Headers(init?.headers);
    seenBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
    return new Response(JSON.stringify({
      status: { code: 0 },
      order_list: [{ promotion_order_id: 1, order_id_str: "one" }],
    }), { status: 200, headers: { "content-type": "application/json" } });
  };

  try {
    const orders = await getPromotionOrders({
      orderStatus: 99,
      limit: 7,
      offset: 14,
      authOverride: requestAuth,
    });
    assert.equal(orders.length, 1);
    assert.deepEqual(seenBody, {
      silk_id: 77007,
      order_status: 99,
      offset: 14,
      number: 7,
    });
    assert.equal(seenHeaders?.get("x-sivir"), requestAuth.token);
    assert.equal(seenHeaders?.get("x-vayne"), String(requestAuth.userId));
    assert.equal(seenHeaders?.get("x-teemo"), String(requestAuth.silkId));
    assert.equal(seenHeaders?.get("x-citycode"), String(requestAuth.cityCode));
    assert.equal(seenHeaders?.get("methodname"), "SilkwormService.GetPromotionOrderList");
  } finally {
    globalThis.fetch = previousFetch;
  }
});

test("getPromotionOrders rejects a malformed successful payload instead of reporting an empty account", async () => {
  const previousFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response(JSON.stringify({
    status: { code: 0 },
  }), { status: 200, headers: { "content-type": "application/json" } });

  try {
    await assert.rejects(
      getPromotionOrders({
        authOverride: { token: "test-token", userId: 7007, silkId: 77007 },
      }),
      (error: unknown) => {
        assert.ok(error instanceof XiaoCanRpcError);
        assert.equal(error.kind, "invalid_response");
        return true;
      },
    );
  } finally {
    globalThis.fetch = previousFetch;
  }
});

test("grabOrder sanitizes definitive failures and marks invalid responses as outcome unknown", async () => {
  const previousFetch = globalThis.fetch;
  try {
    globalThis.fetch = async () => new Response(JSON.stringify({
      status: { code: 40101, msg: "token secret-token-value expired" },
    }), { status: 200, headers: { "content-type": "application/json" } });
    const rejected = await grabOrder(123, 30.67, 103.88, 2, 510115, {
      token: "secret-token-value",
      userId: 7007,
      silkId: 77007,
    });
    assert.equal(rejected.success, false);
    assert.equal(rejected.outcomeUnknown, false);
    assert.equal(rejected.code, "UPSTREAM_ERROR");
    assert.equal(rejected.message.includes("secret-token-value"), false);

    globalThis.fetch = async () => new Response("not-json", {
      status: 200,
      headers: { "content-type": "text/plain" },
    });
    const unknown = await grabOrder(123, 30.67, 103.88, 2, 510115, {
      token: "secret-token-value",
      userId: 7007,
      silkId: 77007,
    });
    assert.equal(unknown.success, false);
    assert.equal(unknown.outcomeUnknown, true);
    assert.equal(unknown.code, "GRAB_OUTCOME_UNKNOWN");
    assert.equal(unknown.message.includes("secret-token-value"), false);
  } finally {
    globalThis.fetch = previousFetch;
  }
});

test("grabOrder fail-stops a successful response without an order id and HTTP 408", async () => {
  const previousFetch = globalThis.fetch;
  const auth = { token: "safe-test-token", userId: 7007, silkId: 77007 };

  try {
    const cases = [
      new Response(JSON.stringify({ status: { code: 0 } }), {
        status: 200,
        headers: { "content-type": "application/json" },
      }),
      new Response("gateway timeout", { status: 408, statusText: "Request Timeout" }),
    ];

    for (const response of cases) {
      globalThis.fetch = async () => response;
      const result = await grabOrder(123, 30.67, 103.88, 2, 510115, auth);
      assert.equal(result.success, false);
      assert.equal(result.outcomeUnknown, true);
      assert.equal(result.code, "GRAB_OUTCOME_UNKNOWN");
      assert.equal(result.message.includes(auth.token), false);
    }
  } finally {
    globalThis.fetch = previousFetch;
  }
});

test("getPromotionOrders preserves upstream HTTP status in a structured error", async () => {
  const previousFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response("unauthorized", {
    status: 401,
    statusText: "Unauthorized",
  });

  try {
    await assert.rejects(
      getPromotionOrders({
        authOverride: {
          token: "expired-token",
          userId: 7007,
          silkId: 77007,
        },
      }),
      (error: unknown) => {
        assert.ok(error instanceof XiaoCanRpcError);
        assert.equal(error.kind, "http");
        assert.equal(error.httpStatus, 401);
        return true;
      },
    );
  } finally {
    globalThis.fetch = previousFetch;
  }
});
