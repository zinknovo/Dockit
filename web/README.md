<h1 align="center">Dockit Web</h1>
<div align="center">English | <a href="./README.zh-CN.md">简体中文</a></div>

## Overview

The web client for Dockit: sign-in and registration, a workspace for documents, files, text tools and the knowledge base, and an Agent page. Every request goes through the gateway.

## Tech Stack

Next.js 16 (App Router) + React 19 + TypeScript + Bootstrap 5 + next-intl + axios

## Local Development

You need Node 26 (see `.nvmrc` in the repository root) and a running backend. The [root README](../README.md) covers the backend.

```bash
npm install
npm run dev     # http://localhost:3000
```

`next.config.mjs` forwards `/api/*` to the gateway at `http://localhost:8080`, so no environment variables are needed locally. To use another backend, copy `.env.example` to `.env.local` and set `NEXT_PUBLIC_API_URL` to its gateway address.

Run `npm run lint` and `npm run build` before committing. CI runs the same two.

There are no preset accounts. Register one, or sign in as `admin` with the backend's `ADMIN_PASSWORD`.

## Pages

| Path | What it does | Backend API |
|---|---|---|
| `/auth/login` `/auth/register` | Sign in, register | `/api/users` |
| `/dashboard` | Documents, file upload and download, summary, keywords, analysis, knowledge base | `/api/documents`, `/api/ai` |
| `/agent` | Submit an Agent task and see its plan and step results | `/api/ai/agent/execute` |

Requests go through `src/lib/http.ts`; sign-in state lives in `src/lib/auth.tsx`.

## License Notice

This project is based on `art-design-pro` (MIT License).

- Original author: Daymychen (art-design-pro).
- The original copyright and license text are retained in `LICENSE`.
- MIT License allows commercial use with proper attribution.
