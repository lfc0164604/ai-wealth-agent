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
}
