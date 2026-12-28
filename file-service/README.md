# file-service

Dockit 的文件服务（:8082）：上传、下载、预览、重命名、移动、复制、删除，以及文件元数据查询。
文件内容存 MinIO，元数据存 MySQL 的 `file_metadata` 表。每个用户一个 bucket，访问前校验归属。整体架构见 [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md)。

文件版本和回收站归 ai-service，原因见 [ADR-0001](../docs/adr/0001-file-lifecycle-ownership.md)。

## 接口

经网关访问，前缀 `/api/files`。

| 接口 | 内容 |
|---|---|
| `POST /upload` `/upload-multiple` | 单文件、多文件上传 |
| `POST /upload-chunk` `/merge-chunk` | 大文件分片上传、合并 |
| `GET /download/{fileId}` `/preview/{fileId}` | 下载、预览 |
| `PUT /{fileId}/rename` `/move` `/copy` | 重命名、移动、复制 |
| `DELETE /{fileId}` | 删除 |
| `GET /metadata/{fileId}` `/list` `/search` `/directory` | 元数据和列表 |

上传、下载、删除都是同步完成的，成功后往 RabbitMQ（`file.*`）发一条事件；消费端目前只记日志。RabbitMQ 不可用时只告警，不影响文件操作。

## 本地运行

需要 MySQL 和 MinIO，用根目录的 `docker-compose-infra.yml` 启动。

```bash
# 在仓库根目录
set -a; source .env; set +a
./mvnw install -pl common -am -DskipTests     # 改过 common 就要重装，否则跑的是旧版本
export MYSQL_HOST=localhost MYSQL_PORT=3307 REDIS_HOST=localhost RABBITMQ_HOST=localhost
export MINIO_ENDPOINT=http://localhost:9000 SPRING_CLOUD_NACOS_DISCOVERY_ENABLED=false
./mvnw spring-boot:run -pl file-service
```
