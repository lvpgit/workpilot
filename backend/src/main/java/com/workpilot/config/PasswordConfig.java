package com.workpilot.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/** 登录和离线密码迁移共用 Argon2id 参数，不额外启用 Web 安全过滤器。 */
@Configuration
public class PasswordConfig {

    /**
     * 为每个密码生成独立随机盐，内存参数以 KiB 为单位。
     * @return 使用 16 字节盐、32 字节哈希、单线程、19 MiB 内存和两轮迭代的编码器
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);
    }
}
