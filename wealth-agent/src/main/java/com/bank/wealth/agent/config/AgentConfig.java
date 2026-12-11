package com.bank.wealth.agent.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 把智能体运行时注册为 Spring Bean，由容器管理生命周期；控制器直接注入 AgentStack。 */
@Configuration
@EnableConfigurationProperties(AgentProperties.class)
public class AgentConfig {

    @Bean(destroyMethod = "close")
    public AgentStack agentStack(AgentProperties props) {
        return AgentStack.open(props);
    }

    /** 前端页面部署在本机其他端口时允许跨域访问接口；只放开本机地址，对外的访问由现场网关控制。 */
    @Bean
    public org.springframework.web.servlet.config.annotation.WebMvcConfigurer corsConfigurer() {
        return new org.springframework.web.servlet.config.annotation.WebMvcConfigurer() {
            @Override
            public void addCorsMappings(org.springframework.web.servlet.config.annotation.CorsRegistry registry) {
                registry.addMapping("/api/**")
                        .allowedOriginPatterns("http://localhost:[*]", "http://127.0.0.1:[*]")
                        .allowedMethods("GET", "POST", "OPTIONS")
                        .allowedHeaders("Content-Type", "X-API-Key");
            }
        };
    }
}
