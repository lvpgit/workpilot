package com.workpilot;

import com.workpilot.config.DotenvLoader;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@MapperScan("com.workpilot.mapper")
@SpringBootApplication
public class WorkPilotApplication {
    public static void main(String[] args) {
        DotenvLoader.load();
        SpringApplication.run(WorkPilotApplication.class, args);
    }
}
