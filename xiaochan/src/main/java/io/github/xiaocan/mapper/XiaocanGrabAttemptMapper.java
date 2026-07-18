package io.github.xiaocan.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.xiaocan.model.entity.XiaocanGrabAttemptEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface XiaocanGrabAttemptMapper extends BaseMapper<XiaocanGrabAttemptEntity> {

    @Select("SELECT * FROM xiaocan_grab_attempt WHERE monitor_config_id = #{configId} FOR UPDATE")
    XiaocanGrabAttemptEntity selectForUpdate(@Param("configId") Integer configId);
}
