package io.github.xiaocan.controller;

import io.github.xiaocan.model.BaseResult;
import io.github.xiaocan.model.dto.XiaocanAccountDTO;
import io.github.xiaocan.model.vo.XiaocanAccountVO;
import io.github.xiaocan.service.XiaocanAccountService;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated Xiaocan account configuration endpoints. */
@RestController
@RequestMapping("/api/xiaocan/config")
public class XiaocanAccountController {

    @Resource
    private XiaocanAccountService xiaocanAccountService;

    @GetMapping
    public BaseResult<XiaocanAccountVO> get() {
        return BaseResult.ok(xiaocanAccountService.getCurrentView());
    }

    @PutMapping
    public BaseResult<XiaocanAccountVO> save(@Valid @RequestBody XiaocanAccountDTO dto) {
        return BaseResult.ok(xiaocanAccountService.saveCurrent(dto));
    }

    @DeleteMapping
    public BaseResult<Void> delete() {
        xiaocanAccountService.deleteCurrent();
        return BaseResult.ok();
    }
}
