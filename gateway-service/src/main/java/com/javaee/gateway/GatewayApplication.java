package com.javaee.gateway;

import com.javaee.common.utils.JwtUtils;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.context.annotation.Import;

/**
 * 网关服务启动类。common 里多是 Servlet 组件，网关是响应式的不能整包扫描，只引入要用的 JwtUtils
 */
@SpringBootApplication
@EnableDiscoveryClient
@Import(JwtUtils.class)
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }

}
