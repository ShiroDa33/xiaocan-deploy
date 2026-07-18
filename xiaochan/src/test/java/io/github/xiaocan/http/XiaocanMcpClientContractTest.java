package io.github.xiaocan.http;

import com.alibaba.fastjson2.JSONObject;
import com.sun.net.httpserver.HttpServer;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.XiaocanAccountEntity;
import io.github.xiaocan.service.XiaocanAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class XiaocanMcpClientContractTest {

    @Test
    void blankOwnerAllowlistFailsClosedBeforeReadingCredentials() {
        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "ownerUserId", "");

        StoreInfo store = new StoreInfo();
        store.setPromotionId(123);
        LocationEntity location = new LocationEntity();
        location.setUserId(7);

        var result = client.grabOrder("request-1", store, location, 2, 7);

        assertFalse(result.isSuccess());
        assertFalse(result.isOrderCreated());
        assertFalse(result.isOutcomeUnknown());
    }

    @Test
    void remotePlainHttpBridgeFailsClosedBeforeReadingCredentials() {
        XiaocanAccountService accounts = mock(XiaocanAccountService.class);
        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "ownerUserId", "7");
        ReflectionTestUtils.setField(client, "baseUrl", "http://example.com:7788");
        ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
        StoreInfo store = new StoreInfo();
        store.setPromotionId(123);

        var result = client.grabOrder("request-1", store, location(7), 2, 7);

        assertFalse(result.isOrderCreated());
        assertFalse(result.isOutcomeUnknown());
        assertTrue(result.getMessage().contains("HTTPS"));
        verify(accounts, never()).getByUserId(7);
    }

    @Test
    void disabledGrabAccountIsAKnownPreflightFailure() {
        XiaocanAccountService accounts = mock(XiaocanAccountService.class);
        XiaocanAccountEntity disabled = account(7, "disabled-token", 7007, 77007);
        disabled.setEnabled(false);
        when(accounts.getByUserId(7)).thenReturn(disabled);
        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "ownerUserId", "7");
        ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:1");
        ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
        StoreInfo store = new StoreInfo();
        store.setPromotionId(123);

        var result = client.grabOrder("request-disabled", store, location(7), 2, 7);

        assertFalse(result.isSuccess());
        assertFalse(result.isOrderCreated());
        assertFalse(result.isOutcomeUnknown());
        assertTrue(result.getMessage().contains("凭据"));
    }

    @Test
    void eachRequestUsesOnlyTheSelectedLocalUsersCredentials() throws Exception {
        List<JSONObject> bodies = new ArrayList<>();
        HttpServer server = startMockBridge(bodies);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "token-seven", 7007, 77007));
            when(accounts.getByUserId(8)).thenReturn(account(8, "token-eight", 8008, 88008));

            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
            StoreInfo store = new StoreInfo();
            store.setPromotionId(123);

            ReflectionTestUtils.setField(client, "ownerUserId", "7");
            client.grabOrder("request-7", store, location(7), 2, 7);
            ReflectionTestUtils.setField(client, "ownerUserId", "8");
            client.grabOrder("request-8", store, location(8), 2, 8);

            assertEquals(2, bodies.size());
            assertRequestAuth(bodies.get(0), "request-7", 7, "token-seven", 7007, 77007);
            assertRequestAuth(bodies.get(1), "request-8", 8, "token-eight", 8008, 88008);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void grabOrderPreservesExplicitUnknownOutcome() throws Exception {
        List<JSONObject> bodies = new ArrayList<>();
        String payload = "{\"success\":false,\"code\":\"GRAB_OUTCOME_UNKNOWN\","
                + "\"outcomeUnknown\":true,\"message\":\"upstream result unavailable\"}";
        HttpServer server = startGrabBridge(bodies, 504, payload);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "token-seven", 7007, 77007));
            XiaocanMcpClient client = configuredClient(accounts, server.getAddress().getPort(), "7");
            StoreInfo store = new StoreInfo();
            store.setPromotionId(123);

            var result = client.grabOrder("request-unknown", store, location(7), 2, 7);

            assertFalse(result.isSuccess());
            assertFalse(result.isOrderCreated());
            assertTrue(result.isOutcomeUnknown());
            assertEquals("GRAB_OUTCOME_UNKNOWN", result.getCode());
            assertEquals(1, bodies.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void grabOrderTreatsBridgeTransportFailureAsUnknownOutcome() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        XiaocanAccountService accounts = mock(XiaocanAccountService.class);
        when(accounts.getByUserId(7)).thenReturn(account(7, "token-seven", 7007, 77007));
        XiaocanMcpClient client = configuredClient(accounts, closedPort, "7");
        StoreInfo store = new StoreInfo();
        store.setPromotionId(123);

        var result = client.grabOrder("request-disconnected", store, location(7), 2, 7);

        assertFalse(result.isSuccess());
        assertFalse(result.isOrderCreated());
        assertTrue(result.isOutcomeUnknown());
        assertEquals("GRAB_OUTCOME_UNKNOWN", result.getCode());
        assertTrue(result.getMessage().contains("最近订单"));
    }

    @Test
    void recentOrdersReportsMissingCredentialsWithoutCallingBridge() {
        XiaocanAccountService accounts = mock(XiaocanAccountService.class);
        when(accounts.getByUserId(7)).thenReturn(null);

        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
        ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:1");

        var result = client.getRecentOrders(7);

        assertFalse(result.isSuccess());
        assertFalse(result.isConfigured());
        assertFalse(result.isAuthenticated());
        assertEquals("ACCOUNT_NOT_CONFIGURED", result.getCode());
        assertFalse(result.isAutoGrabAuthorized());
        assertEquals("OWNER_ALLOWLIST_EMPTY", result.getAutoGrabBlockReason());
        assertEquals(0, result.getTotal());
        verify(accounts).getByUserId(7);
    }

    @Test
    void recentOrdersReportsDisabledAccountWithoutCallingBridge() {
        XiaocanAccountService accounts = mock(XiaocanAccountService.class);
        XiaocanAccountEntity disabled = account(7, "disabled-token", 7007, 77007);
        disabled.setEnabled(false);
        when(accounts.getByUserId(7)).thenReturn(disabled);

        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
        ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:1");
        ReflectionTestUtils.setField(client, "ownerUserId", "7");

        var result = client.getRecentOrders(7);

        assertFalse(result.isSuccess());
        assertTrue(result.isConfigured());
        assertFalse(result.isAuthenticated());
        assertTrue(result.isAutoGrabAuthorized());
        assertEquals("ACCOUNT_DISABLED", result.getCode());
        assertTrue(result.getOrders().isEmpty());
        verify(accounts).getByUserId(7);
    }

    @Test
    void recentOrdersParsesProjectionAndNeverReturnsCredentials() throws Exception {
        List<JSONObject> bodies = new ArrayList<>();
        String payload = "{"
                + "\"success\":true,\"code\":\"OK\",\"source\":\"request\","
                + "\"authStatus\":{\"configured\":true,\"valid\":true},"
                + "\"total\":1,\"orders\":[{"
                + "\"promotionOrderId\":9001,\"orderIdStr\":\"XC-9001\","
                + "\"storeName\":\"测试门店\",\"status\":2,"
                + "\"createdAt\":\"2026-07-19T10:20:30+08:00\","
                + "\"createTime\":1784427630,\"orderAmount\":18.5,"
                + "\"cashbackAmount\":16,\"promotionId\":1188,\"platform\":2}]}";
        HttpServer server = startOrdersBridge(bodies, 200, payload);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "secret-token", 7007, 77007));
            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
            ReflectionTestUtils.setField(client, "ownerUserId", "7");

            var result = client.getRecentOrders(7);

            assertTrue(result.isSuccess());
            assertTrue(result.isConfigured());
            assertTrue(result.isAuthenticated());
            assertTrue(result.isAutoGrabAuthorized());
            assertNull(result.getAutoGrabBlockReason());
            assertEquals("OK", result.getCode());
            assertEquals(1, result.getTotal());
            assertEquals(1, result.getOrders().size());
            assertEquals(9001L, result.getOrders().get(0).getPromotionOrderId());
            assertEquals("测试门店", result.getOrders().get(0).getStoreName());
            assertEquals("2026-07-19T10:20:30+08:00", result.getOrders().get(0).getCreatedAt());
            assertNotNull(bodies.get(0));
            assertEquals(7, bodies.get(0).getIntValue("accountId"));
            assertEquals("secret-token", bodies.get(0).getJSONObject("auth").getString("token"));
            // The public result must be an order projection only.
            assertFalse(result.toString().contains("secret-token"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recentOrdersExposesInvalidTokenStatus() throws Exception {
        String payload = "{\"success\":false,\"code\":\"XIAOCAN_AUTH_INVALID\","
                + "\"message\":\"token expired\",\"authStatus\":{\"configured\":true,\"valid\":false},"
                + "\"total\":0,\"orders\":[]}";
        HttpServer server = startOrdersBridge(new ArrayList<>(), 401, payload);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "expired-token", 7007, 77007));
            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
            ReflectionTestUtils.setField(client, "ownerUserId", "7");

            var result = client.getRecentOrders(7);

            assertFalse(result.isSuccess());
            assertTrue(result.isConfigured());
            assertFalse(result.isAuthenticated());
            assertEquals("XIAOCAN_AUTH_INVALID", result.getCode());
            assertTrue(result.getMessage().contains("token"));
            assertTrue(result.getOrders().isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recentOrdersRejectsMalformedBridgeResponseWithoutLeakingAuth() throws Exception {
        HttpServer server = startOrdersBridge(new ArrayList<>(), 200, "not-json");
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "malformed-secret", 7007, 77007));
            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "ownerUserId", "7");
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);

            var result = client.getRecentOrders(7);

            assertFalse(result.isSuccess());
            assertEquals("INVALID_BRIDGE_RESPONSE", result.getCode());
            assertTrue(result.isConfigured());
            assertFalse(result.toString().contains("malformed-secret"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recentOrdersRejectsIncompleteSuccessfulBridgeResponse() throws Exception {
        String payload = "{\"success\":true,\"code\":\"OK\","
                + "\"authStatus\":{\"configured\":true,\"valid\":true},\"total\":0}";
        HttpServer server = startOrdersBridge(new ArrayList<>(), 200, payload);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "secret-token", 7007, 77007));
            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "ownerUserId", "7");
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);

            var result = client.getRecentOrders(7);

            assertFalse(result.isSuccess());
            assertTrue(result.isConfigured());
            assertFalse(result.isAuthenticated());
            assertEquals("INVALID_BRIDGE_RESPONSE", result.getCode());
            assertTrue(result.getOrders().isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recentOrdersDoesNotTreatUnclassifiedBridge401AsExpiredXiaocanToken() throws Exception {
        String payload = "{\"success\":false,\"message\":\"Unauthorized\"}";
        HttpServer server = startOrdersBridge(new ArrayList<>(), 401, payload);
        try {
            XiaocanAccountService accounts = mock(XiaocanAccountService.class);
            when(accounts.getByUserId(7)).thenReturn(account(7, "healthy-token", 7007, 77007));
            XiaocanMcpClient client = new XiaocanMcpClient();
            ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(client, "bridgeToken", "wrong-bridge-token");
            ReflectionTestUtils.setField(client, "timeoutMs", 2000);
            ReflectionTestUtils.setField(client, "ownerUserId", "7");
            ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);

            var result = client.getRecentOrders(7);

            assertFalse(result.isSuccess());
            assertTrue(result.isConfigured());
            assertFalse(result.isAuthenticated());
            assertEquals("BRIDGE_UNAUTHORIZED", result.getCode());
            assertTrue(result.getMessage().contains("bridge token"));
            assertFalse(result.getMessage().contains("小蚕 token"));
        } finally {
            server.stop(0);
        }
    }

    private HttpServer startMockBridge(List<JSONObject> bodies) throws IOException {
        return startGrabBridge(bodies, 200, "{\"success\":false,\"message\":\"mock-no-order\"}");
    }

    private HttpServer startGrabBridge(List<JSONObject> bodies, int status, String responseBody)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/xiaocan/grab-order", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            bodies.add(JSONObject.parseObject(new String(request, StandardCharsets.UTF_8)));
            byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        return server;
    }

    private XiaocanMcpClient configuredClient(XiaocanAccountService accounts, int port, String ownerId) {
        XiaocanMcpClient client = new XiaocanMcpClient();
        ReflectionTestUtils.setField(client, "baseUrl", "http://127.0.0.1:" + port);
        ReflectionTestUtils.setField(client, "bridgeToken", "");
        ReflectionTestUtils.setField(client, "timeoutMs", 2000);
        ReflectionTestUtils.setField(client, "xiaocanAccountService", accounts);
        ReflectionTestUtils.setField(client, "ownerUserId", ownerId);
        return client;
    }

    private HttpServer startOrdersBridge(List<JSONObject> bodies, int status, String responseBody)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/xiaocan/orders", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            bodies.add(JSONObject.parseObject(new String(request, StandardCharsets.UTF_8)));
            byte[] response = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        return server;
    }

    private XiaocanAccountEntity account(int localUserId, String token, int userId, int silkId) {
        XiaocanAccountEntity account = new XiaocanAccountEntity();
        account.setUserId(localUserId);
        account.setXiaocanToken(token);
        account.setXiaocanUserId(userId);
        account.setSilkId(silkId);
        account.setEnabled(true);
        account.setCityCode(510115);
        return account;
    }

    private LocationEntity location(int userId) {
        LocationEntity location = new LocationEntity();
        location.setUserId(userId);
        location.setCityCode(510115);
        location.setLatitude("30.676992");
        location.setLongitude("103.885092");
        return location;
    }

    private void assertRequestAuth(JSONObject body, String requestId, int accountId,
                                   String token, int userId, int silkId) {
        assertEquals(requestId, body.getString("requestId"));
        assertEquals(accountId, body.getIntValue("accountId"));
        JSONObject auth = body.getJSONObject("auth");
        assertEquals(token, auth.getString("token"));
        assertEquals(userId, auth.getIntValue("userId"));
        assertEquals(silkId, auth.getIntValue("silkId"));
        assertEquals(510115, auth.getIntValue("cityCode"));
    }
}
