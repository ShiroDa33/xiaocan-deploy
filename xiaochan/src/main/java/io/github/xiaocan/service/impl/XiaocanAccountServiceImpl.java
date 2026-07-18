package io.github.xiaocan.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import io.github.xiaocan.config.BusinessException;
import io.github.xiaocan.mapper.XiaocanAccountMapper;
import io.github.xiaocan.model.dto.XiaocanAccountDTO;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.entity.XiaocanAccountEntity;
import io.github.xiaocan.model.vo.XiaocanAccountVO;
import io.github.xiaocan.service.UserService;
import io.github.xiaocan.service.XiaocanAccountService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;

/** Default account-scoped credential implementation. */
@Service
public class XiaocanAccountServiceImpl extends ServiceImpl<XiaocanAccountMapper, XiaocanAccountEntity>
        implements XiaocanAccountService {

    @Resource
    private UserService userService;

    @Override
    public XiaocanAccountEntity getByUserId(Integer userId) {
        if (userId == null) {
            return null;
        }
        return lambdaQuery().eq(XiaocanAccountEntity::getUserId, userId).oneOpt().orElse(null);
    }

    @Override
    public XiaocanAccountVO getCurrentView() {
        UserEntity user = userService.getByCurrentRequest();
        return toView(getByUserId(user.getId()));
    }

    @Override
    public XiaocanAccountVO saveCurrent(XiaocanAccountDTO dto) {
        UserEntity user = userService.getByCurrentRequest();
        XiaocanAccountEntity entity = getByUserId(user.getId());
        if (entity == null) {
            entity = new XiaocanAccountEntity();
            entity.setUserId(user.getId());
            entity.setEnabled(true);
        }

        if (dto.getToken() != null) {
            if (!StringUtils.hasText(dto.getToken())) {
                throw new BusinessException("小蚕 token 不能为空；如需保留原值请省略该字段");
            }
            entity.setXiaocanToken(dto.getToken().trim());
        }
        if (dto.getUserId() != null) {
            entity.setXiaocanUserId(dto.getUserId());
        }
        if (dto.getSilkId() != null) {
            entity.setSilkId(dto.getSilkId());
        }
        // PUT replaces the optional fallback location fields. The frontend
        // always submits their current values, so clearing an input must also
        // clear the stored fallback instead of silently retaining it.
        entity.setCityCode(dto.getCityCode());
        entity.setLatitude(toPlainString(dto.getLatitude()));
        entity.setLongitude(toPlainString(dto.getLongitude()));
        if (dto.getEnabled() != null) {
            entity.setEnabled(dto.getEnabled());
        }

        if (!hasCredentialsIgnoringEnabled(entity)) {
            throw new BusinessException("请填写完整的小蚕 token、用户ID和 silkId");
        }
        saveOrUpdate(entity);
        return toView(entity);
    }

    @Override
    public void deleteCurrent() {
        UserEntity user = userService.getByCurrentRequest();
        lambdaUpdate().eq(XiaocanAccountEntity::getUserId, user.getId()).remove();
    }

    /** Used by the bridge client without exposing the secret to a controller. */
    public boolean hasCredentials(XiaocanAccountEntity account) {
        return account != null
                && Boolean.TRUE.equals(account.getEnabled())
                && StringUtils.hasText(account.getXiaocanToken())
                && account.getXiaocanUserId() != null && account.getXiaocanUserId() > 0
                && account.getSilkId() != null && account.getSilkId() > 0;
    }

    private XiaocanAccountVO toView(XiaocanAccountEntity entity) {
        XiaocanAccountVO vo = new XiaocanAccountVO();
        if (entity == null) {
            vo.setConfigured(false);
            vo.setHasCredentials(false);
            vo.setHasToken(false);
            vo.setEnabled(false);
            // City/coordinates are optional in the account page; a monitor's
            // saved location supplies them for scheduled requests.
            vo.setCityCode(null);
            return vo;
        }
        boolean hasCredentials = hasCredentialsIgnoringEnabled(entity);
        vo.setConfigured(hasCredentials);
        vo.setHasCredentials(hasCredentials);
        vo.setHasToken(StringUtils.hasText(entity.getXiaocanToken()));
        vo.setTokenMasked(mask(entity.getXiaocanToken()));
        vo.setUserId(entity.getXiaocanUserId());
        vo.setSilkId(entity.getSilkId());
        vo.setCityCode(entity.getCityCode());
        vo.setLatitude(toDecimal(entity.getLatitude()));
        vo.setLongitude(toDecimal(entity.getLongitude()));
        vo.setEnabled(entity.getEnabled());
        vo.setCreateTime(entity.getCreateTime());
        vo.setUpdateTime(entity.getUpdateTime());
        vo.setUpdatedAt(entity.getUpdateTime());
        return vo;
    }

    private boolean hasCredentialsIgnoringEnabled(XiaocanAccountEntity entity) {
        return entity != null
                && StringUtils.hasText(entity.getXiaocanToken())
                && entity.getXiaocanUserId() != null && entity.getXiaocanUserId() > 0
                && entity.getSilkId() != null && entity.getSilkId() > 0;
    }

    private String mask(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        String value = token.trim();
        if (value.length() <= 8) {
            return "********";
        }
        return value.substring(0, 4) + "..." + value.substring(value.length() - 4);
    }

    private BigDecimal toDecimal(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String toPlainString(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
