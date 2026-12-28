package com.javaee.aiservice.agent;

import com.javaee.aiservice.config.MultiModelConfig;
import com.javaee.aiservice.provider.OpenAICompatProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 对话是流式接收的：长回答不能被超时误杀，接口没动静必须在超时内失败，半截回答不能当成完整的。
 */
@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OpenAIAIServiceTest {

    private static final int TIMEOUT_MS = 800;

    private HttpServer server;
    private volatile String requestBody;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void joinsTheStreamedAnswerAndLeavesOutTheReasoning() throws IOException {
        ChatProvider model = modelThat(out -> {
            send(out, "{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"先想一下\"}}]}");
            send(out, "{\"choices\":[{\"delta\":{\"content\":\"你\"},\"finish_reason\":null}]}");
            send(out, "{\"choices\":[{\"delta\":{\"content\":\"好\"},\"finish_reason\":\"stop\"}]}");
            send(out, "{\"choices\":[],\"usage\":{\"completion_tokens\":2}}");
            send(out, "[DONE]");
        });

        assertThat(model.callChat("打个招呼")).isEqualTo("你好");
        assertThat(requestBody).contains("\"stream\":true", "\"model\":\"real-model-name\"", "打个招呼");
    }

    @Test
    void anAnswerLongerThanTheTimeoutIsKeptWhileContentKeepsComing() throws IOException {
        ChatProvider model = modelThat(out -> {
            for (int i = 0; i < 8; i++) {
                send(out, piece("段"));
                Thread.sleep(TIMEOUT_MS / 4);
            }
            send(out, "[DONE]");
        });

        assertThat(model.callChat("写长一点")).isEqualTo("段".repeat(8));
    }

    @Test
    void failsWhenNothingComesBack() throws IOException {
        ChatProvider model = modelThat(out -> Thread.sleep(60_000));

        assertThatThrownBy(() -> model.callChat("在吗")).hasMessageContaining("Read timed out");
    }

    /** 断流后只等一个超时：Spring 关闭响应时会把剩余内容读完，不先断开就会再等一轮。 */
    @Test
    void failsAfterOneTimeoutWhenTheAnswerStopsHalfway() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        ChatProvider model = modelThat(out -> {
            send(out, piece("前半句"));
            if (calls.incrementAndGet() > 1) {
                Thread.sleep(60_000);
            }
            send(out, "[DONE]");
        });
        model.callChat("先正常调用一次，排除类加载的时间");

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> model.callChat("在吗")).hasMessageContaining("Read timed out");
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofMillis(TIMEOUT_MS * 7 / 4));
    }

    @Test
    void failsWhenTheTlsHandshakeGetsNoReply() throws IOException {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ChatProvider model = model("https://localhost:" + silent.getLocalPort());

            assertThatThrownBy(() -> model.callChat("在吗")).hasMessageContaining("Read timed out");
        }
    }

    @Test
    void aStreamCutShortIsAFailureNotAShortAnswer() throws IOException {
        ChatProvider model = modelThat(out ->
                send(out, "{\"choices\":[{\"delta\":{\"content\":\"前半句\"},\"finish_reason\":\"\"}]}"));

        assertThatThrownBy(() -> model.callChat("在吗")).hasMessageContaining("不完整");
    }

    @Test
    void anErrorSentInsideTheStreamIsReported() throws IOException {
        ChatProvider model = modelThat(out -> {
            send(out, piece("前半句"));
            send(out, "{\"error\":{\"message\":\"server overloaded\"}}");
            send(out, "[DONE]");
        });

        assertThatThrownBy(() -> model.callChat("在吗")).hasMessageContaining("server overloaded");
    }

    private interface Answer {
        void writeTo(OutputStream out) throws Exception;
    }

    /** 起一个按 answer 说话的假模型接口。响应头在第一次写出时才发，没写就是完全没动静。 */
    private ChatProvider modelThat(Answer answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/chat/completions", exchange -> {
            requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            OutputStream out = new OutputStream() {
                private boolean started;

                @Override
                public void write(int b) throws IOException {
                    write(new byte[]{(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int off, int len) throws IOException {
                    if (!started) {
                        started = true;
                        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                        exchange.sendResponseHeaders(200, 0);
                    }
                    exchange.getResponseBody().write(bytes, off, len);
                    exchange.getResponseBody().flush();
                }
            };
            try (exchange) {
                answer.writeTo(out);
            } catch (Exception ignored) {
                // 客户端超时后会断开，写不进去是正常的
            }
        });
        server.start();
        return model("http://localhost:" + server.getAddress().getPort());
    }

    /** 走 provider 创建，把"配置里的超时传到客户端"这段也测到 */
    private static ChatProvider model(String baseUrl) {
        MultiModelConfig.ModelConfig config = new MultiModelConfig.ModelConfig();
        config.setApiKey("test-key");
        config.setBaseUrl(baseUrl);
        config.setApiModelName("real-model-name");
        config.setTimeoutMs(TIMEOUT_MS);
        return new OpenAICompatProvider().create("test-model", config);
    }

    private static String piece(String text) {
        return "{\"choices\":[{\"delta\":{\"content\":\"" + text + "\"}}]}";
    }

    private static void send(OutputStream out, String data) throws IOException {
        out.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
    }
}
