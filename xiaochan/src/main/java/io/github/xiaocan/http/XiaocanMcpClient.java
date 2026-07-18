package io.github.xiaocan.http;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import io.github.xiaocan.model.StoreInfo;
import io.github.xiaocan.model.XiaocanGrabResult;
import io.github.xiaocan.model.entity.LocationEntity;
import io.github.xiaocan.model.entity.XiaocanAccountEntity;
import io.github.xiaocan.model.vo.XiaocanOrderVO;
import io.github.xiaocan.model.vo.XiaocanOrdersVO;
import io.github.xiaocan.service.XiaocanAccountService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * HTTP client for the local Xiaocan workflow MCP bridge.
 *
 * <p>Signing stays inside MCP. Java supplies the authenticated user's stored
 * credentials as an immutable per-request auth object so accounts cannot leak
 * across concurrent bridge calls.</p>
 */
@Slf4j
@Component
public class XiaocanMcpClient {

    private static final String GRAB_PATH = "/internal/xiaocan/grab-order";
    private static final String ORDERS_PATH = "/internal/xiaocan/orders";

    @Value("${xiaocan.mcp.url:http://127.0.0.1:7788}")
    private String baseUrl;

    @Value("${xiaocan.mcp.bridge-token:}")
    private String bridgeToken;

    @Value("${xiaocan.mcp.timeout-ms:7000}")
    private int timeoutMs;

    @Value("${xiaocan.mcp.owner-user-id:}")
    private String ownerUserId;

    @Resource
    private XiaocanAccountService xiaocanAccountService;

    public XiaocanGrabResult grabOrder(String requestId,
                                       StoreInfo storeInfo,
                                       LocationEntity location,
                                       int platform,
                                       Integer localUserId) {
        XiaocanGrabResult failed = failure(requestId, storeInfo, "未执行自动抢单");
        if (storeInfo == null || storeInfo.getPromotionId() == null || storeInfo.getPromotionId() <= 0) {
            failed.setMessage("活动缺少有效 promotionId");
            return failed;
        }
        if (location == null) {
            failed.setMessage("位置不存在");
            return failed;
        }
        if (!isOwnerUser(localUserId)) {
            failed.setMessage("自动抢单未授权当前用户");
            return failed;
        }
        if (!isSecureBridgeUrl(baseUrl)) {
            failed.setMessage("MCP bridge 必须使用 HTTPS；仅本机 loopback 可使用 HTTP");
            return failed;
        }
        if (location.getUserId() == null || !location.getUserId().equals(localUserId)) {
            failed.setMessage("监控用户与位置用户不一致");
            return failed;
        }
        XiaocanAccountEntity account = xiaocanAccountService.getByUserId(localUserId);
        if (!hasEnabledCredentials(account)) {
            failed.setMessage("当前用户尚未配置或启用小蚕抢单凭据");
            return failed;
        }

        Integer cityCode = location.getCityCode() != null && location.getCityCode() > 0
                ? location.getCityCode()
                : account.getCityCode();
        if (cityCode == null || cityCode <= 0) {
            failed.setMessage("位置和小蚕账号均缺少有效城市编码");
            return failed;
        }

        final BigDecimal latitude;
        final BigDecimal longitude;
        try {
            String latitudeValue = hasText(location.getLatitude())
                    ? location.getLatitude() : account.getLatitude();
            String longitudeValue = hasText(location.getLongitude())
                    ? location.getLongitude() : account.getLongitude();
            latitude = new BigDecimal(latitudeValue);
            longitude = new BigDecimal(longitudeValue);
        } catch (Exception e) {
            failed.setMessage("位置坐标格式不正确");
            return failed;
        }

        Map<String, Object> body = new HashMap<>();
        body.put("requestId", requestId);
        body.put("promotionId", storeInfo.getPromotionId());
        body.put("lat", latitude);
        body.put("lng", longitude);
        body.put("storePlatform", platform);
        body.put("cityCode", cityCode);
        body.put("accountId", localUserId);
        Map<String, Object> auth = new HashMap<>();
        auth.put("token", account.getXiaocanToken());
        auth.put("userId", account.getXiaocanUserId());
        auth.put("silkId", account.getSilkId());
        // The monitor location is authoritative for a scheduled grab. Keep
        // the request-scoped auth city aligned with the body and coordinates;
        // the account city is only a fallback when the location has none.
        auth.put("cityCode", cityCode);
        body.put("auth", auth);

        String url = trimTrailingSlash(baseUrl) + GRAB_PATH;
        HttpResponse response = null;
        try {
            HttpRequest request = HttpRequest.post(url)
                    .header("Content-Type", "application/json")
                    .timeout(Math.max(timeoutMs, 1000))
                    .body(JSONObject.toJSONString(body));
            if (bridgeToken != null && !bridgeToken.isBlank()) {
                request.header("X-Bridge-Token", bridgeToken);
            }

            response = request.execute();
            String responseBody = response.body();
            JSONObject json = JSONObject.parseObject(responseBody);
            XiaocanGrabResult result = parseResult(json, requestId, storeInfo);
            if (!response.isOk()) {
                result.setSuccess(false);
                if (result.getMessage() == null || result.getMessage().isBlank()) {
                    result.setMessage("MCP bridge HTTP 状态码: " + response.getStatus());
                }
            }
            return result;
        } catch (Exception e) {
            log.error("自动抢单 bridge 请求结果未知 requestId={}, promotionId={}: {}",
                    requestId, storeInfo.getPromotionId(), e.getMessage());
            failed.setCode("GRAB_OUTCOME_UNKNOWN");
            failed.setOutcomeUnknown(true);
            failed.setMessage("MCP bridge 请求已发起但未取得可信结果，请先查看最近订单确认");
            return failed;
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    /**
     * Reads the current user's recent Xiaocan orders through the protected
     * bridge. This is deliberately separate from the automatic-grab owner
     * allowlist: an authenticated user may diagnose their own credentials,
     * while real quota grabbing remains fail-closed until the deployment
     * allowlist is configured.
     */
    public XiaocanOrdersVO getRecentOrders(Integer localUserId) {
        XiaocanOrdersVO failed = orderFailure("未执行订单查询");
        if (localUserId == null || localUserId <= 0) {
            failed.setCode("LOCAL_USER_INVALID");
            failed.setMessage("当前登录用户无效");
            failed.setAutoGrabBlockReason("LOCAL_USER_INVALID");
            return failed;
        }
        if (ownerUserId == null || ownerUserId.isBlank()) {
            failed.setAutoGrabBlockReason("OWNER_ALLOWLIST_EMPTY");
        } else if (!isOwnerUser(localUserId)) {
            failed.setAutoGrabBlockReason("OWNER_USER_MISMATCH");
        } else {
            failed.setAutoGrabAuthorized(true);
        }
        if (!isSecureBridgeUrl(baseUrl)) {
            failed.setCode("BRIDGE_URL_INVALID");
            failed.setMessage("MCP bridge 必须使用 HTTPS；仅本机 loopback 可使用 HTTP");
            return failed;
        }

        XiaocanAccountEntity account = xiaocanAccountService.getByUserId(localUserId);
        if (account == null || !hasText(account.getXiaocanToken())
                || account.getXiaocanUserId() == null || account.getXiaocanUserId() <= 0
                || account.getSilkId() == null || account.getSilkId() <= 0) {
            failed.setCode("ACCOUNT_NOT_CONFIGURED");
            failed.setMessage("当前用户尚未配置完整的小蚕抢单凭据");
            return failed;
        }
        failed.setConfigured(true);
        if (!Boolean.TRUE.equals(account.getEnabled())) {
            failed.setCode("ACCOUNT_DISABLED");
            failed.setMessage("小蚕账号已停用");
            return failed;
        }

        Map<String, Object> body = new HashMap<>();
        body.put("accountId", localUserId);
        body.put("orderStatus", 99);
        body.put("limit", 20);
        Map<String, Object> auth = new HashMap<>();
        auth.put("token", account.getXiaocanToken());
        auth.put("userId", account.getXiaocanUserId());
        auth.put("silkId", account.getSilkId());
        if (account.getCityCode() != null && account.getCityCode() > 0) {
            auth.put("cityCode", account.getCityCode());
        }
        body.put("auth", auth);

        HttpResponse response = null;
        try {
            HttpRequest request = HttpRequest.post(trimTrailingSlash(baseUrl) + ORDERS_PATH)
                    .header("Content-Type", "application/json")
                    .timeout(Math.max(timeoutMs, 1000))
                    .body(JSONObject.toJSONString(body));
            if (bridgeToken != null && !bridgeToken.isBlank()) {
                request.header("X-Bridge-Token", bridgeToken);
            }
            response = request.execute();
            JSONObject json;
            try {
                json = JSONObject.parseObject(response.body());
            } catch (Exception parseError) {
                failed.setConfigured(true);
                if (response.getStatus() == 401) {
                    failed.setCode("BRIDGE_UNAUTHORIZED");
                    failed.setMessage("MCP bridge 鉴权失败，请检查 bridge token");
                } else {
                    failed.setCode("INVALID_BRIDGE_RESPONSE");
                    failed.setMessage("MCP bridge 返回了无效 JSON");
                }
                return failed;
            }
            XiaocanOrdersVO result = parseOrdersResult(json, response.getStatus());
            // A malformed/empty body should still be reported as a diagnostic
            // failure rather than throwing through the authenticated API.
            if (json == null) {
                result.setCode("INVALID_BRIDGE_RESPONSE");
                result.setMessage("MCP bridge 返回了空或无效响应");
            }
            String bridgeCode = json == null ? null : json.getString("code");
            if (response.getStatus() == 401 && (bridgeCode == null || bridgeCode.isBlank())) {
                result.setAuthenticated(false);
                result.setCode("BRIDGE_UNAUTHORIZED");
                result.setMessage("MCP bridge 鉴权失败，请检查 bridge token");
            } else if (response.getStatus() == 401) {
                // Only an explicit upstream diagnostic may prove that the
                // Xiaocan token is invalid. An unclassified 401 commonly
                // comes from the bridge/reverse proxy authentication layer.
                result.setAuthenticated(false);
            } else if (response.getStatus() == 503) {
                result.setCode(defaultCode(result.getCode(), "MCP_AUTH_UNAVAILABLE"));
                result.setMessage(defaultMessage(result.getMessage(), "MCP 未配置小蚕登录凭据"));
            } else if (!response.isOk() && (result.getCode() == null || result.getCode().isBlank())) {
                result.setCode("UPSTREAM_ERROR");
                result.setMessage("MCP bridge HTTP 状态码: " + response.getStatus());
            }
            // The local account was complete and enabled; preserve that fact
            // even when the bridge reports an upstream authentication error.
            result.setConfigured(true);
            result.setAutoGrabAuthorized(failed.isAutoGrabAuthorized());
            result.setAutoGrabBlockReason(failed.getAutoGrabBlockReason());
            return result;
        } catch (Exception e) {
            log.warn("小蚕订单查询 bridge 调用失败 localUserId={}: {}", localUserId, e.getMessage());
            failed.setCode("BRIDGE_ERROR");
            failed.setMessage("MCP bridge 调用失败，请检查服务状态");
            return failed;
        } finally {
            if (response != null) {
                response.close();
            }
        }
    }

    private XiaocanGrabResult parseResult(JSONObject json, String requestId, StoreInfo storeInfo) {
        String responseMessage = json == null ? "MCP 返回为空" : json.getString("message");
        XiaocanGrabResult result = failure(requestId, storeInfo, responseMessage);
        if (json == null) {
            return result;
        }
        String code = json.getString("code");
        result.setCode(code);
        result.setOutcomeUnknown(Boolean.TRUE.equals(json.getBoolean("outcomeUnknown"))
                || "GRAB_OUTCOME_UNKNOWN".equals(code));
        result.setSuccess(Boolean.TRUE.equals(json.getBoolean("success")));
        String responseRequestId = json.getString("requestId");
        result.setRequestId(responseRequestId == null ? requestId : responseRequestId);
        Integer responsePromotionId = json.getInteger("promotionId");
        result.setPromotionId(responsePromotionId == null ? storeInfo.getPromotionId() : responsePromotionId);
        result.setPromotionOrderId(json.getLong("promotionOrderId"));
        result.setOrderId(json.getString("orderId"));
        result.setTimeout(json.getLong("timeout"));
        result.setWarning(json.getString("warning"));
        result.setMessage(json.getString("message"));
        return result;
    }

    private XiaocanOrdersVO parseOrdersResult(JSONObject json, int httpStatus) {
        XiaocanOrdersVO result = orderFailure("MCP bridge 返回为空");
        if (json == null) {
            return result;
        }
        if (!isValidSuccessfulOrdersPayload(json)) {
            result.setCode("INVALID_BRIDGE_RESPONSE");
            result.setMessage("MCP bridge 返回的订单响应结构不完整");
            return result;
        }
        result.setSuccess(Boolean.TRUE.equals(json.getBoolean("success")));
        result.setCode(json.getString("code"));
        result.setMessage(json.getString("message"));
        result.setSource(json.getString("source"));
        Integer total = json.getInteger("total");
        result.setTotal(total == null ? 0 : Math.max(total, 0));

        JSONObject authStatus = json.getJSONObject("authStatus");
        if (authStatus != null) {
            Boolean configured = authStatus.getBoolean("configured");
            Boolean valid = authStatus.getBoolean("valid");
            if (configured != null) {
                result.setConfigured(configured);
            }
            if (valid != null) {
                result.setAuthenticated(valid);
            }
        }
        if (httpStatus == 401) {
            result.setAuthenticated(false);
        } else if (result.isSuccess()) {
            result.setAuthenticated(true);
        }

        List<XiaocanOrderVO> orders = new ArrayList<>();
        var rawOrders = json.getJSONArray("orders");
        if (rawOrders != null) {
            for (Object raw : rawOrders) {
                if (!(raw instanceof JSONObject order)) {
                    continue;
                }
                XiaocanOrderVO vo = new XiaocanOrderVO();
                vo.setPromotionOrderId(order.getLong("promotionOrderId"));
                vo.setOrderIdStr(order.getString("orderIdStr"));
                vo.setStoreName(order.getString("storeName"));
                vo.setStatus(order.getInteger("status"));
                vo.setCreatedAt(order.getString("createdAt"));
                vo.setCreateTime(order.getLong("createTime"));
                vo.setOrderAmount(order.getBigDecimal("orderAmount"));
                vo.setCashbackAmount(order.getBigDecimal("cashbackAmount"));
                vo.setPromotionId(order.getInteger("promotionId"));
                vo.setPlatform(order.getInteger("platform"));
                orders.add(vo);
            }
        }
        result.setOrders(orders);
        if (result.getTotal() == 0) {
            result.setTotal(orders.size());
        }
        if (!result.isSuccess() && (result.getCode() == null || result.getCode().isBlank()) && httpStatus >= 500) {
            result.setCode("UPSTREAM_ERROR");
        }
        return result;
    }

    private boolean isValidSuccessfulOrdersPayload(JSONObject json) {
        if (!Boolean.TRUE.equals(json.get("success"))) {
            return true;
        }
        Object total = json.get("total");
        Object orders = json.get("orders");
        JSONObject authStatus = json.getJSONObject("authStatus");
        return total instanceof Number number
                && number.longValue() >= 0
                && orders instanceof JSONArray
                && authStatus != null
                && Boolean.TRUE.equals(authStatus.get("configured"))
                && Boolean.TRUE.equals(authStatus.get("valid"));
    }

    private XiaocanOrdersVO orderFailure(String message) {
        XiaocanOrdersVO result = new XiaocanOrdersVO();
        result.setSuccess(false);
        result.setConfigured(false);
        result.setAuthenticated(false);
        result.setCode("ORDER_QUERY_FAILED");
        result.setMessage(message);
        result.setTotal(0);
        result.setOrders(new ArrayList<>());
        return result;
    }

    private String defaultCode(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String defaultMessage(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private XiaocanGrabResult failure(String requestId, StoreInfo storeInfo, String message) {
        XiaocanGrabResult result = new XiaocanGrabResult();
        result.setSuccess(false);
        result.setRequestId(requestId);
        result.setPromotionId(storeInfo == null ? null : storeInfo.getPromotionId());
        result.setMessage(message);
        return result;
    }

    private String trimTrailingSlash(String value) {
        if (value == null || value.isBlank()) {
            return "http://127.0.0.1:7788";
        }
        return value.replaceFirst("/+$", "");
    }

    private boolean isOwnerUser(Integer userId) {
        if (userId == null) {
            return false;
        }
        // Automatic grabbing is fail-closed until the deployment explicitly
        // names the local application user allowed to use this MCP account.
        if (ownerUserId == null || ownerUserId.isBlank()) {
            return false;
        }
        try {
            return Integer.parseInt(ownerUserId.trim()) == userId;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private boolean hasEnabledCredentials(XiaocanAccountEntity account) {
        return account != null
                && Boolean.TRUE.equals(account.getEnabled())
                && hasText(account.getXiaocanToken())
                && account.getXiaocanUserId() != null && account.getXiaocanUserId() > 0
                && account.getSilkId() != null && account.getSilkId() > 0;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private boolean isSecureBridgeUrl(String value) {
        try {
            URI uri = URI.create(trimTrailingSlash(value));
            if ("https".equalsIgnoreCase(uri.getScheme())) {
                return true;
            }
            if (!"http".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            String host = uri.getHost();
            return "127.0.0.1".equals(host)
                    || "localhost".equalsIgnoreCase(host)
                    || "::1".equals(host);
        } catch (Exception e) {
            return false;
        }
    }
}
