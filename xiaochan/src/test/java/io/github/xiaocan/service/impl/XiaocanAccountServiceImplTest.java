package io.github.xiaocan.service.impl;

import io.github.xiaocan.model.dto.XiaocanAccountDTO;
import io.github.xiaocan.model.entity.UserEntity;
import io.github.xiaocan.model.entity.XiaocanAccountEntity;
import io.github.xiaocan.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class XiaocanAccountServiceImplTest {

    @Test
    void omittedTokenKeepsExistingSecretAndResponseStaysMasked() {
        XiaocanAccountEntity existing = new XiaocanAccountEntity();
        existing.setId(1L);
        existing.setUserId(7);
        existing.setXiaocanToken("secret-token-value");
        existing.setXiaocanUserId(7007);
        existing.setSilkId(77007);
        existing.setEnabled(true);
        StubAccountService service = new StubAccountService(existing);
        UserService users = mock(UserService.class);
        UserEntity user = new UserEntity();
        user.setId(7);
        when(users.getByCurrentRequest()).thenReturn(user);
        ReflectionTestUtils.setField(service, "userService", users);

        XiaocanAccountDTO update = new XiaocanAccountDTO();
        update.setCityCode(510115);
        var view = service.saveCurrent(update);

        assertEquals("secret-token-value", service.saved.getXiaocanToken());
        assertEquals("secr...alue", view.getTokenMasked());
        assertFalse(view.getTokenMasked().contains("secret-token-value"));
        assertTrue(view.isConfigured());
        assertEquals(510115, view.getCityCode());
    }

    @Test
    void newAccountDoesNotInventAShanghaiCityDefault() {
        StubAccountService service = new StubAccountService(null);
        UserService users = mock(UserService.class);
        UserEntity user = new UserEntity();
        user.setId(7);
        when(users.getByCurrentRequest()).thenReturn(user);
        ReflectionTestUtils.setField(service, "userService", users);
        XiaocanAccountDTO create = new XiaocanAccountDTO();
        create.setToken("secret-token-value");
        create.setUserId(7007);
        create.setSilkId(77007);

        var view = service.saveCurrent(create);

        assertNull(service.saved.getCityCode());
        assertNull(view.getCityCode());
    }

    private static final class StubAccountService extends XiaocanAccountServiceImpl {
        private XiaocanAccountEntity saved;

        private StubAccountService(XiaocanAccountEntity existing) {
            this.saved = existing;
        }

        @Override
        public XiaocanAccountEntity getByUserId(Integer userId) {
            return saved != null && saved.getUserId().equals(userId) ? saved : null;
        }

        @Override
        public boolean saveOrUpdate(XiaocanAccountEntity entity) {
            saved = entity;
            return true;
        }
    }
}
