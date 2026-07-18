package io.github.xiaocan.controller;

import io.github.xiaocan.http.XiaocanMcpClient;
import io.github.xiaocan.model.BaseResult;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.vo.XiaocanOrdersVO;
import io.github.xiaocan.service.UserService;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated read-only Xiaocan order diagnostics. */
@RestController
@RequestMapping("/api/xiaocan")
public class XiaocanOrderController {

    @Resource
    private XiaocanMcpClient xiaocanMcpClient;

    @Resource
    private UserService userService;

    /**
     * Query the latest promotion orders for the current local account.
     * Upstream credential failures are represented in the data projection so
     * the UI can distinguish an expired Xiaocan token from an empty order list.
     */
    @GetMapping("/orders")
    public BaseResult<XiaocanOrdersVO> recentOrders() {
        UserEntity user = userService.getByCurrentRequest();
        return BaseResult.ok(xiaocanMcpClient.getRecentOrders(user.getId()));
    }
}
