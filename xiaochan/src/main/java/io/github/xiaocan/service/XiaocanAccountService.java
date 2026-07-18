package io.github.xiaocan.service;

import com.baomidou.mybatisplus.extension.service.IService;
import io.github.xiaocan.model.dto.XiaocanAccountDTO;
import io.github.xiaocan.model.entity.XiaocanAccountEntity;
import io.github.xiaocan.model.vo.XiaocanAccountVO;

/** Account-scoped Xiaocan credential service. */
public interface XiaocanAccountService extends IService<XiaocanAccountEntity> {

    XiaocanAccountEntity getByUserId(Integer userId);

    XiaocanAccountVO getCurrentView();

    XiaocanAccountVO saveCurrent(XiaocanAccountDTO dto);

    void deleteCurrent();
}
