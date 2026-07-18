package io.github.xiaocan.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.xiaocan.model.dto.XiaocanAccountDTO;
import io.github.xiaocan.model.vo.XiaocanAccountVO;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XiaocanAccountContractTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptsFrontendCredentialNamesAndLegacyAliases() throws Exception {
        XiaocanAccountDTO current = mapper.readValue(
                "{\"token\":\"secret\",\"userId\":7007,\"silkId\":77007,\"cityCode\":510115}",
                XiaocanAccountDTO.class);
        assertEquals("secret", current.getToken());
        assertEquals(7007, current.getUserId());

        XiaocanAccountDTO legacy = mapper.readValue(
                "{\"xiaocanToken\":\"legacy\",\"xiaocanUserId\":7,\"silkId\":8}",
                XiaocanAccountDTO.class);
        assertEquals("legacy", legacy.getToken());
        assertEquals(7, legacy.getUserId());
    }

    @Test
    void publicViewDoesNotExposePlainToken() throws Exception {
        XiaocanAccountVO view = new XiaocanAccountVO();
        view.setHasToken(true);
        view.setHasCredentials(true);
        view.setTokenMasked("secr...oken");
        view.setUserId(7007);

        String json = mapper.writeValueAsString(view);
        assertTrue(json.contains("tokenMasked"));
        assertTrue(json.contains("hasToken"));
        assertFalse(json.contains("secret-token"));
    }
}
