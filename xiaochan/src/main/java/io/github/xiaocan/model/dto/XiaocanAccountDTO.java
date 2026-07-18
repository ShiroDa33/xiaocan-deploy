package io.github.xiaocan.model.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.ToString;

import java.math.BigDecimal;

/**
 * Xiaocan account update payload.
 *
 * <p>{@code token == null} means "keep the existing token". An empty
 * token is rejected so a browser form cannot accidentally erase credentials.</p>
 */
@Data
@ToString(exclude = "token")
public class XiaocanAccountDTO {

    @JsonAlias("xiaocanToken")
    @Size(max = 1024, message = "小蚕 token 长度不能超过1024")
    private String token;

    @JsonAlias("xiaocanUserId")
    @Min(value = 1, message = "小蚕用户ID必须大于0")
    private Integer userId;

    @Min(value = 1, message = "silkId必须大于0")
    private Integer silkId;

    @Min(value = 1, message = "城市编码必须大于0")
    @Max(value = 999999, message = "城市编码格式不正确")
    private Integer cityCode;

    @DecimalMin(value = "-90", message = "纬度不能小于-90")
    @DecimalMax(value = "90", message = "纬度不能大于90")
    private BigDecimal latitude;

    @DecimalMin(value = "-180", message = "经度不能小于-180")
    @DecimalMax(value = "180", message = "经度不能大于180")
    private BigDecimal longitude;

    private Boolean enabled;
}
