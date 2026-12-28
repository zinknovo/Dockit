<h1 align="center">Dockit 前端</h1>
<div align="center"><a href="./README.md">English</a> | 简体中文</div>

## 概述

Dockit 的网页端：登录注册、工作台（文档、文件、文本处理、知识库）和 Agent 任务。所有请求都经过网关。

## 技术栈

Next.js 16（App Router）+ React 19 + TypeScript + Bootstrap 5 + next-intl + axios

## 本地开发

需要 Node 26（版本见仓库根目录的 `.nvmrc`）和已经启动的后端，后端跑法见[根目录 README](../README.md)。

```bash
npm install
npm run dev     # http://localhost:3000
```

`next.config.mjs` 会把 `/api/*` 转发到 `http://localhost:8080`（网关），本地不用配环境变量。要连别处的后端，把 `.env.example` 复制成 `.env.local`，在 `NEXT_PUBLIC_API_URL` 里填网关地址。

提交前跑 `npm run lint` 和 `npm run build`，和 CI 一致。

没有预置账号：自己注册一个，或者用后端 `ADMIN_PASSWORD` 对应的 `admin` 登录。

## 页面

| 路径 | 内容 | 后端接口 |
|---|---|---|
| `/auth/login` `/auth/register` | 登录、注册 | `/api/users` |
| `/dashboard` | 工作台：文档、文件上传下载、摘要、关键词、分析、知识库 | `/api/documents`、`/api/ai` |
| `/agent` | 提交 Agent 任务，查看计划和每步结果 | `/api/ai/agent/execute` |

请求层在 `src/lib/http.ts`，登录状态在 `src/lib/auth.tsx`。

## 许可证声明

本项目基于 `art-design-pro`（MIT License）。

- 原作者：Daymychen（art-design-pro）。
- 已保留原作者版权与许可证文本，见 `LICENSE`
- MIT 许可证允许商用，但需保留版权与许可证声明
