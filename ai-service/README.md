# ai-service

Dockit 的 AI 服务（:8083）：对话、RAG 知识库、Agent 执行、异步 AI 任务、AIOps 监控，以及文件版本和回收站。
机制和取舍见 [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md)，压测数据见 [docs/rag-benchmark.md](../docs/rag-benchmark.md)，这里只放代码地图和跑法。

## 代码地图

| 包 | 内容 |
|---|---|
| `agent/execution` | Agent 执行器：规划、逐步执行、审批、反思重规划、每步快照与中断恢复 |
| `agent/execution/tool` | 18 个 Agent Tool，一个工具一个类，参数定义和执行写在一起 |
| `agent/execution/task` | 任务快照、运行租约、取消标记（Redis） |
| `agent` | 模型调用入口、提示词模板、知识索引管道 |
| `rag` | 切分、批量 embedding 与限速、Qdrant 存取、倒排 BM25、RRF 融合、精排 |
| `conversation` | 对话历史和结构化上下文（Redis） |
| `async` | RabbitMQ 上的 AI 任务：摘要、关键词、分析、对话、Agent |
| `provider` `factory` `config` | 按配置注册模型，统一走 OpenAI 兼容接口 |
| `service` | 文本处理，文件上传、下载、删除、恢复、版本 |
| `skills` | 上传、下载、HTML PPT 三个技能 |
| `aiops` | 分段计时、故障检测、告警、Prometheus 指标 |

## 接口

经网关访问，完整定义见 Swagger：`http://localhost:8083/swagger-ui.html`。

| 前缀 | 内容 |
|---|---|
| `/api/ai/agent` | 执行 `/execute`、`/chat`；任务 `/tasks`（查询、取消、续接、单步重试）；审批 `/approvals` |
| `/api/ai/async` | 提交异步任务，按 jobId 查结果 |
| `/api/ai/rag` | 索引、检索、问答 |
| `/api/ai` | 摘要、关键词、分析、文件上传下载、回收站、版本切换 |
| `/api/ai/aiops` | 指标、故障 |
| `/api/skills` | 直接调用技能 |

Agent 任务的状态：`running`、`action_required`（等用户确认或补参数）、`interrupted`（执行中途进程没了，对 `/tasks/{traceId}/continue` 传 `{}` 从断点接着跑）、`success`、`error`、`cancelled`。
自带的调试页 `/agent-workbench.html` 能看任务、审批和续接。

## 本地运行

启动至少要有 Redis；检索要 Qdrant，异步任务要 RabbitMQ，文件操作要 MinIO。

```bash
# 在仓库根目录
set -a; source .env; set +a
./mvnw install -pl common -am -DskipTests     # 改过 common 就要重装，否则跑的是旧版本
./mvnw spring-boot:run -pl ai-service -Dspring-boot.run.profiles=local
```

加模型只改 `application.yml` 的 `spring.ai.models.list`。换 embedding 模型要先删掉 Qdrant 的 `dockit-docs`，再重新入库。

模型的回答是流式接收的，60 秒没有新内容就按失败处理。有的模型思考时不吐内容，在它的条目里加 `timeout-ms` 调大。

## 测试

```bash
./mvnw -pl common,ai-service -am test -Dtest='!*ApplicationTests,!AllModelsTest' -Dsurefire.failIfNoSpecifiedTests=false
```

三个基准测试默认跳过，跑法写在各自的类注释里：`RagBenchmarkTest`、`BatchEmbeddingBenchmarkTest`、`ScanVsInvertedMicroBenchmarkTest`。
