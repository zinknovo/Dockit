package com.javaee.aiservice.rag;

import com.javaee.aiservice.config.SegmentConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 批量 embedding 基准（手工运行，默认跳过）：多篇约 2 万字的文档，逐篇对比
 * A) 逐段调用，每段一次请求（批量改造前的做法）
 * B) 批量分片，每 10 段一次请求（{@link DocumentVectorizer#vectorizeBatch}）
 * 的 embedding 阶段耗时。两侧的分段、模型、账户都相同，只差请求数。
 * <p>
 * B 侧跑两遍：一遍按生产的 token 限速，一遍放开限速，把"批量省下的时间"和"限速占掉的时间"分开看。
 * 不写 Qdrant：写库步骤两侧相同，不影响差值。
 * <p>
 * 只起 embedding 和分段的 bean，分段参数、模型、端点、限速都用生产配置；不需要数据库和中间件，
 * 但会真实调用 embedding 接口（默认 5 篇，约 40 万估算 token，一分钟左右）。运行：
 * {@code set -a; source .env; set +a; ./mvnw -pl common,ai-service -am test -Dtest=BatchEmbeddingBenchmarkTest
 * -Dbenchmark=true -Dsurefire.failIfNoSpecifiedTests=false}
 */
@SpringBootTest(classes = {DocumentVectorizer.class, SegmentConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named = "benchmark", matches = "true")
class BatchEmbeddingBenchmarkTest {

    private static final Logger log = LoggerFactory.getLogger(BatchEmbeddingBenchmarkTest.class);

    private static final int DOC_CHARS = 20_000;
    private static final long UNTHROTTLED = 1_000_000_000L;

    private enum Mode { SINGLE, BATCH, BATCH_UNTHROTTLED }

    @Autowired
    private DocumentVectorizer vectorizer;

    @Autowired
    private FixedLengthSegmentStrategy segmentStrategy;

    @Value("${spring.ai.embedding.tokens-per-second}")
    private long productionTokensPerSecond;

    @Test
    void singleVsBatchPerDocument() {
        int docs = Integer.getInteger("benchmark.docs", 5);
        Mode[] modes = Mode.values();
        Map<Mode, List<Long>> costs = new EnumMap<>(Mode.class);
        for (Mode mode : modes) {
            costs.put(mode, new ArrayList<>());
        }

        embed(new String[]{"预热连接"}, Mode.SINGLE);
        for (int doc = 0; doc < docs; doc++) {
            String content = RagBenchmarkTest.syntheticDocumentOfSize(DOC_CHARS, doc);
            String[] segments = segmentStrategy.segment("benchmark-batch-" + doc, content).stream()
                    .map(SegmentStrategy.Segment::getContent)
                    .toArray(String[]::new);
            // 每篇轮换先后顺序，抵消网络波动和服务端缓存的影响
            for (int i = 0; i < modes.length; i++) {
                Mode mode = modes[(doc + i) % modes.length];
                costs.get(mode).add(embed(segments, mode));
            }
            log.info("第 {} 篇 | {} 字 {} 段 | 先跑 {} | 逐段 {}ms | 批量 {}ms | 批量放开限速 {}ms",
                    doc + 1, content.length(), segments.length, modes[doc % modes.length],
                    costs.get(Mode.SINGLE).getLast(), costs.get(Mode.BATCH).getLast(),
                    costs.get(Mode.BATCH_UNTHROTTLED).getLast());
        }

        log.info("--------- 汇总（{} 篇，限速 {} token/s）---------", docs, productionTokensPerSecond);
        long single = median(costs.get(Mode.SINGLE));
        for (Mode mode : modes) {
            List<Long> sorted = costs.get(mode).stream().sorted().toList();
            log.info("{}: 中位数 {}ms | 平均 {}ms | 范围 {}~{}ms | 相对逐段 {}x", mode, median(sorted),
                    Math.round(sorted.stream().mapToLong(Long::longValue).average().orElse(0)),
                    sorted.getFirst(), sorted.getLast(), String.format("%.1f", (double) single / median(sorted)));
        }
    }

    private long embed(String[] segments, Mode mode) {
        ReflectionTestUtils.setField(vectorizer, "tokensPerSecond",
                mode == Mode.BATCH_UNTHROTTLED ? UNTHROTTLED : productionTokensPerSecond);
        // 限速器是进程级静态变量，清零后每次都从空闲状态开始，等同于单独上传一篇
        ((AtomicLong) ReflectionTestUtils.getField(DocumentVectorizer.class, "NEXT_AVAILABLE_AT")).set(0);

        long start = System.nanoTime();
        if (mode == Mode.SINGLE) {
            for (String segment : segments) {
                vectorizer.vectorize(segment);
            }
        } else {
            vectorizer.vectorizeBatch(segments);
        }
        return (System.nanoTime() - start) / 1_000_000;
    }

    private static long median(List<Long> values) {
        List<Long> sorted = values.stream().sorted().toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
    }
}
