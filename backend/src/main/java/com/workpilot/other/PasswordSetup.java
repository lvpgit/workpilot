package com.workpilot.other;

import com.workpilot.config.PasswordConfig;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.Console;
import java.nio.CharBuffer;
import java.util.Arrays;

/** 显式执行的离线密码初始化工具。只加载数据源和密码组件，不启动业务服务。 */
@Import(PasswordConfig.class)
@ImportAutoConfiguration({DataSourceAutoConfiguration.class, JdbcTemplateAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class})
public class PasswordSetup {

    /** 使用后端现有数据源配置迁移账号密码；任何一条失败都会回滚本批次。 */
    public static void run() {
        try (var context = new SpringApplicationBuilder(PasswordSetup.class)
                .web(WebApplicationType.NONE).run()) {
            var jdbc = context.getBean(JdbcTemplate.class);
            var encoder = context.getBean(PasswordEncoder.class);
            var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            Integer count = transaction.execute(status -> migrate(jdbc, encoder, System.console()));
            System.out.println("密码初始化完成，更新账号数：" + count);
        }
    }

    /**
     * 只处理旧明文和待初始化的账号，不重新编码已有的哈希。
     * @param jdbc 当前事务的数据访问对象
     * @param encoder 与登录服务相同的密码编码器
     * @param console 新账号录入密码的本地终端，纯旧库迁移时可为空
     * @return 成功更新的账号数
     */
    static int migrate(JdbcTemplate jdbc, PasswordEncoder encoder, Console console) {
        Integer applied = jdbc.queryForObject("""
                SELECT COUNT(*) FROM workpilot_schema_migrations WHERE version = '002_ticket_access'
                """, Integer.class);
        if (!Integer.valueOf(1).equals(applied)) {
            throw new IllegalStateException("请先执行工单权限迁移脚本 002_ticket_access.sql");
        }

        int updated = 0;
        for (var row : jdbc.queryForList("SELECT id, username, password FROM users ORDER BY id FOR UPDATE")) {
            String password = (String) row.get("password");
            if (password.startsWith("$argon2id$")) {
                continue;
            }
            String hash = password.isBlank()
                    ? promptForHash(console, (String) row.get("username"), encoder)
                    : encoder.encode(password);
            if (hash != null) {
                updated += jdbc.update("UPDATE users SET password = ? WHERE id = ?", hash, row.get("id"));
            }
        }
        return updated;
    }

    /**
     * 在终端隐藏输入初始密码，空输入表示暂不启用该账号的登录。
     * @param console 本地交互终端
     * @param username 待设置密码的登录名
     * @param encoder 密码编码器
     * @return 新的密码哈希；跳过该账号时返回 null
     */
    private static String promptForHash(Console console, String username, PasswordEncoder encoder) {
        if (console == null) {
            throw new IllegalStateException("请在本机交互终端执行密码初始化命令");
        }
        char[] first = console.readPassword("为 %s 设置密码（至少 12 个字符，回车跳过）：", username);
        if (first == null) {
            throw new IllegalStateException("密码输入已取消");
        }
        char[] confirm = null;
        try {
            if (first.length == 0) {
                return null;
            }
            if (first.length < 12 || CharBuffer.wrap(first).chars().allMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("密码至少需要 12 个字符且不能全为空白");
            }
            confirm = console.readPassword("再次输入密码：");
            if (!Arrays.equals(first, confirm)) {
                throw new IllegalArgumentException("两次密码不一致，本次修改已取消");
            }
            return encoder.encode(CharBuffer.wrap(first));
        } finally {
            Arrays.fill(first, (char) 0);
            if (confirm != null) {
                Arrays.fill(confirm, (char) 0);
            }
        }
    }
}
