/**
 * API 接口类型定义模块（Next.js 版）
 */

declare namespace Api {
  /** 认证类型 */
  namespace Auth {
    interface LoginParams {
      userName: string
      password: string
    }
  }
}
