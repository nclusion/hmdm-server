package com.hmdm.persistence.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface PushWorkerAccessMapper {
    @Select("SELECT enabled FROM pushWorkerAccess WHERE id = 1")
    Boolean enabled();

    @Update("UPDATE pushWorkerAccess SET enabled = #{enabled} WHERE id = 1")
    int setEnabled(@Param("enabled") boolean enabled);
}
