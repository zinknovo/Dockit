package com.javaee.aiservice.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * OpenAI 兼容的对话接口。用流式接收，拼成完整回答再返回：非流式要等全文生成完才有第一个字节，
 * 长回答实测要 36~222 秒，和接口卡住分不开；流式下内容一直在来，隔一阵没动静就是卡住了。
 */
public class OpenAIAIService implements ChatProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenAIAIService.class);
    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final String apiKey;
    private final String baseUrl;
    private final String modelCode;
    private final String modelName;
    private final String apiModelName;
    private final boolean enabled;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    /**
     * @param timeoutMs 多久收不到新内容就放弃，不限制整个回答的总时长
     */
    public OpenAIAIService(String apiKey, String baseUrl, String modelCode, String modelName,
                           String apiModelName, boolean enabled, int timeoutMs) {
        this.apiKey = apiKey;
        this.baseUrl = baseUrl;
        this.modelCode = modelCode;
        this.modelName = modelName;
        this.apiModelName = apiModelName;
        this.enabled = enabled;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        requestFactory.setReadTimeout(timeoutMs);
        this.restTemplate = new RestTemplate(requestFactory);
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public String getProviderName() {
        return "openai-compatible";
    }

    @Override
    public String callChat(String prompt) {
        if (!enabled) {
            throw new RuntimeException("Model " + modelName + " is disabled");
        }

        log.info("调用OpenAI兼容接口模型: {}, prompt长度: {}", modelName, prompt.length());

        try {
            // 构建请求头
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Authorization", "Bearer " + apiKey);

            // 构建请求体
            Map<String, Object> message = new HashMap<>();
            message.put("role", "user");
            message.put("content", prompt);

            Map<String, Object> requestBody = new HashMap<>();
            requestBody.put("model", apiModelName != null && !apiModelName.isEmpty() ? apiModelName : modelCode);
            requestBody.put("messages", new Object[]{message});
            requestBody.put("stream", true);

            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);

            // 发送请求
            String url = baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions";
            String content = restTemplate.execute(url, HttpMethod.POST,
                    restTemplate.httpEntityCallback(entity), this::readAnswer);
            log.info("{}响应成功", modelName);
            return content;

        } catch (Exception e) {
            log.error("调用{}失败", modelName, e);
            throw new RuntimeException("调用" + modelName + "失败: " + e.getMessage(), e);
        }
    }

    /**
     * 逐行读事件流，拼出完整回答。思考过程在 reasoning_content 里，不算回答。
     * 没等到结束标记就断开的，按失败处理，不把半截回答当成完整的。
     */
    private String readAnswer(ClientHttpResponse response) throws IOException {
        StringBuilder answer = new StringBuilder();
        boolean finished = false;
        // 出错时要先断开：RestTemplate 关闭响应前会读完剩余内容，流卡住的话会再等一个超时
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getBody(), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring("data:".length()).trim();
                if ("[DONE]".equals(data)) {
                    finished = true;
                    break;
                }
                JsonNode event = objectMapper.readTree(data);
                if (event.hasNonNull("error")) {
                    throw new RuntimeException("API返回错误: " + event.get("error"));
                }
                JsonNode choice = event.path("choices").path(0);
                answer.append(choice.path("delta").path("content").asText(""));
                // 有的厂商中间事件里带的是空串，不算结束
                finished |= !choice.path("finish_reason").asText("").isEmpty();
            }
        }
        if (!finished || answer.isEmpty()) {
            throw new RuntimeException("API返回结果为空或不完整");
        }
        return answer.toString();
    }

    @Override
    public String getModelName() {
        return modelName;
    }

    @Override
    public boolean isAvailable() {
        return enabled;
    }
}
