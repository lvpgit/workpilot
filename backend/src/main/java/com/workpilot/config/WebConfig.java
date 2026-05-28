
package com.workpilot.config;

import com.workpilot.common.RoleInterceptor;
import io.swagger.v3.oas.models.ExternalDocumentation;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@Slf4j
public class WebConfig implements WebMvcConfigurer {
    private final RoleInterceptor roleInterceptor;

    public WebConfig(RoleInterceptor roleInterceptor) {
        this.roleInterceptor = roleInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 拦截所有请求，但排除文档端点、静态资源和健康检查
        registry.addInterceptor(roleInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns(
                        "/doc.html",            // Knife4j 文档页面
                        "/swagger-ui.html",     // Swagger UI 页面
                        "/swagger-ui/**",       // Swagger UI 静态资源
                        "/v3/api-docs",         // OpenAPI 文档端点
                        "/v3/api-docs/**",      // OpenAPI 配置端点
                        "/swagger-resources/**",// Swagger/Knife4j 兼容资源
                        "/webjars/**",          // WebJars 静态资源（js/css）
                        "/actuator/**",         // Spring Boot Actuator
                        "/static/**",           // 静态资源
                        "/favicon.ico"          // 网站图标
                );
    }

    @Bean
    public OpenAPI workPilotOpenAPI() {
        log.info("准备生成接口文档...");
        return new OpenAPI()
                .info(new Info()
                        .title("WorkPilot项目接口文档")
                        .version("2.0")
                        .description("WorkPilot项目接口文档")
                        .contact(new Contact().name("WorkPilot")))
                .externalDocs(new ExternalDocumentation()
                        .description("WorkPilot 文档")
                        .url("http://localhost:8080/api/doc.html"));
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Swagger UI 页面和静态资源
        registry.addResourceHandler("/doc.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/swagger-ui.html").addResourceLocations("classpath:/META-INF/resources/");
        registry.addResourceHandler("/webjars/**").addResourceLocations("classpath:/META-INF/resources/webjars/");
        // 备注：如果你使用了自定义的 doc.html（如把 swagger-ui 改名），保留 /doc.html 映射
    }
}
