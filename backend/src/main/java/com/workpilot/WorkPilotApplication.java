package com.workpilot;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@MapperScan("com.workpilot.mapper")
@SpringBootApplication
public class WorkPilotApplication {
    public static void main(String[] args) {
        SpringApplication.run(WorkPilotApplication.class, args);
    }
}

