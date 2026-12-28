package com.javaee.aiservice.rag;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 回归：5xx 必须重试（此前按消息子串 " 5" 判定，匹配不到 "500 Internal Server Error"）；
 * 请求没有响应时要超时并重试，不能一直等。
 */
class DocumentVectorizerTest {

    private final RestTemplate restTemplate = mock(RestTemplate.class);

    private DocumentVectorizer vectorizer() {
        DocumentVectorizer vectorizer = new DocumentVectorizer();
        ReflectionTestUtils.setField(vectorizer, "apiKey", "test-key");
        ReflectionTestUtils.setField(vectorizer, "baseUrl", "http://localhost:8080");
        ReflectionTestUtils.setField(vectorizer, "model", "test-model");
        ReflectionTestUtils.setField(vectorizer, "restTemplate", restTemplate);
        return vectorizer;
    }

    @Test
    void serverErrorIsRetriedThreeTimesThenFails() {
        DocumentVectorizer vectorizer = vectorizer();
        when(restTemplate.exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class)))
                .thenThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> vectorizer.vectorize("文本"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("批量向量化失败");

        // 1 次原始调用 + 3 次重试（1s/2s/3s 退避）
        verify(restTemplate, times(4))
                .exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class));
    }

    @Test
    void clientErrorIsNotRetried() {
        DocumentVectorizer vectorizer = vectorizer();
        when(restTemplate.exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class)))
                .thenThrow(new HttpClientErrorException(HttpStatus.BAD_REQUEST));

        assertThatThrownBy(() -> vectorizer.vectorize("文本"))
                .isInstanceOf(RuntimeException.class);

        verify(restTemplate, times(1))
                .exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class));
    }

    @Test
    void recoversAfterTransientServerError() {
        DocumentVectorizer vectorizer = vectorizer();
        when(restTemplate.exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class)))
                .thenThrow(new HttpServerErrorException(HttpStatus.BAD_GATEWAY))
                .thenThrow(new HttpServerErrorException(HttpStatus.BAD_GATEWAY))
                .thenReturn(new ResponseEntity<>("{\"data\":[{\"embedding\":[0.1,0.2,0.3]}]}", HttpStatus.OK));

        float[] embedding = vectorizer.vectorize("文本");

        assertThat(embedding).containsExactly(0.1f, 0.2f, 0.3f);
        verify(restTemplate, times(3))
                .exchange(any(String.class), any(HttpMethod.class), any(), eq(String.class));
    }

    @ParameterizedTest(name = "第一次响应发出 {0} 字节后卡住")
    @ValueSource(ints = {0, 10})
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aStalledRequestTimesOutAndIsRetried(int bytesBeforeStall) throws IOException {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/embeddings", exchange -> {
            byte[] body = "{\"data\":[{\"embedding\":[0.1,0.2,0.3]}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            if (requests.incrementAndGet() == 1) {
                if (bytesBeforeStall > 0) {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body, 0, bytesBeforeStall);
                    exchange.getResponseBody().flush();
                }
                return;
            }
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            DocumentVectorizer vectorizer = vectorizer();
            ReflectionTestUtils.setField(vectorizer, "baseUrl", "http://localhost:" + server.getAddress().getPort());
            ReflectionTestUtils.setField(vectorizer, "timeoutMs", 300);
            vectorizer.createRestTemplate();

            assertThat(vectorizer.vectorize("文本")).containsExactly(0.1f, 0.2f, 0.3f);
            assertThat(requests).hasValue(2);
        } finally {
            server.stop(0);
        }
    }
}
