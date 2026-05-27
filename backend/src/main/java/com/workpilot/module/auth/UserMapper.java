package com.workpilot.module.auth;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface UserMapper {

    @Select("""
            SELECT id, username, password, display_name, role_code, created_at
            FROM users
            WHERE username = #{username}
            """)
    CurrentUser findByUsername(String username);
}
