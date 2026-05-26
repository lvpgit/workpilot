package com.workpilot.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI workPilotOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("WorkPilot API")
                        .version("0.1.0")
                        .description("Enterprise knowledge, ticket, and Agent workflow APIs."));
    }
}
