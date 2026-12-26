package com.workpilot;

import com.workpilot.config.DotenvLoader;
import com.workpilot.other.PasswordSetup;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@MapperScan("com.workpilot.mapper")
@SpringBootApplication
public class WorkPilotApplication {
    /**
     * 正常启动业务应用；只有显式指定离线命令时才允许修改密码。
     * @param args 应用启动参数
     */
    public static void main(String[] args) {
        DotenvLoader.load();
        if (args.length == 1 && "--setup-passwords".equals(args[0])) {
            PasswordSetup.run();
            return;
        }
        SpringApplication.run(WorkPilotApplication.class, args);
    }
}
