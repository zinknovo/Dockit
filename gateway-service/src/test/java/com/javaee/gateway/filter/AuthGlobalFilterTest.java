package com.javaee.gateway.filter;

import com.javaee.common.utils.JwtUtils;
import com.javaee.gateway.util.RabbitMQUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AuthGlobalFilterTest {

    private final JwtUtils jwt = new JwtUtils("a".repeat(32));
    private final AuthGlobalFilter filter = new AuthGlobalFilter(mock(RabbitMQUtil.class), jwt);

    /** 放行时转发给下游的请求；被拦下则为 null */
    private ServerWebExchange forwarded;

    @ParameterizedTest
    @ValueSource(strings = {"/api/users/login", "/api/users/register", "/api/users/refresh"})
    void theseEndpointsNeedNoLogin(String path) {
        request(path, null);

        assertThat(forwarded).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/users/7", "/api/users/lookup", "/api/users/login/../7", "/api/users/login/7", "/api/ai/agent/tasks"})
    void everythingElseIsRejectedWithoutAToken(String path) {
        assertThat(request(path, null)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(forwarded).isNull();
    }

    @Test
    void aValidTokenPassesTheUserOnToTheService() {
        request("/api/users/7", jwt.generateToken(7L, "alice", "USER"));

        assertThat(forwarded.getRequest().getHeaders().getFirst("X-User-Id")).isEqualTo("7");
    }

    private Object request(String path, String token) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get(path);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        GatewayFilterChain chain = next -> {
            forwarded = next;
            return Mono.empty();
        };
        filter.filter(exchange, chain).block();
        return exchange.getResponse().getStatusCode();
    }
}
