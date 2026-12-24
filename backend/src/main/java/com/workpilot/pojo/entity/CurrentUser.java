package com.workpilot.pojo.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 登录或恢复会话时读取的账号信息。权限由角色关系表提供，不读取旧的 role_code。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CurrentUser {
    private Long id;
    private String username;
    @JsonIgnore
    @ToString.Exclude
    private String password;
    private String displayName;
    private Long departmentId;
    private boolean enabled;
}
