import api, { getHttpStatus } from './index'

interface XiaocanReadinessData {
  success?: boolean
  configured?: boolean
  authenticated?: boolean
  autoGrabAuthorized?: boolean
  autoGrabBlockReason?: string | null
  code?: string | null
  message?: string | null
  total?: number
  orders?: unknown[]
}

export interface AutoGrabReadiness {
  ready: boolean
  message: string
  data?: XiaocanReadinessData
}

function failureMessage(data: XiaocanReadinessData) {
  switch (data.code) {
    case 'ACCOUNT_NOT_CONFIGURED':
      return '请先在“小蚕配置”中填写完整的 Token、用户 ID 和设备 ID'
    case 'ACCOUNT_DISABLED':
      return '小蚕账号开关已停用，请先在“小蚕配置”中启用账号'
    case 'XIAOCAN_AUTH_INVALID':
      return '小蚕 Token 无效或已过期，请更新 Token 后重试'
    case 'BRIDGE_UNAUTHORIZED':
      return 'MCP bridge 鉴权失败，请检查 bridge token 配置'
    case 'MCP_AUTH_UNAVAILABLE':
      return 'MCP 未获得可用的小蚕账号凭据'
    case 'XIAOCAN_TIMEOUT':
      return '小蚕订单验证超时，请稍后重试'
    case 'BRIDGE_ERROR':
    case 'BRIDGE_URL_INVALID':
    case 'UPSTREAM_ERROR':
      return data.message || '小蚕订单验证服务不可用，请检查 MCP 服务'
    default:
      return data.message || '小蚕账号尚未通过订单查询验证'
  }
}

function authorizationMessage(reason?: string | null) {
  switch (reason) {
    case 'OWNER_ALLOWLIST_EMPTY':
      return '后端尚未配置自动抢单用户白名单，当前不会执行真实抢单'
    case 'OWNER_USER_MISMATCH':
      return '当前本站用户不在后端自动抢单白名单中'
    default:
      return '后端未授权当前本站用户执行自动抢单'
  }
}

export async function checkAutoGrabReadiness(): Promise<AutoGrabReadiness> {
  try {
    const response = await api.get('/api/xiaocan/orders', undefined, { suppressGlobalError: true })
    const data = (response.data?.data || {}) as XiaocanReadinessData
    if (data.success === true && (
      data.configured !== true
      || data.authenticated !== true
      || typeof data.total !== 'number'
      || !Array.isArray(data.orders)
    )) {
      return { ready: false, message: '小蚕订单验证响应格式异常，请检查 MCP 服务', data }
    }
    if (data.success !== true || data.authenticated !== true) {
      return { ready: false, message: failureMessage(data), data }
    }
    if (data.autoGrabAuthorized !== true) {
      return {
        ready: false,
        message: authorizationMessage(data.autoGrabBlockReason),
        data,
      }
    }
    return { ready: true, message: '小蚕账号与自动抢单授权验证通过', data }
  } catch (error: unknown) {
    if (getHttpStatus(error) === 401) {
      return { ready: false, message: '本站登录已失效，请重新登录后再启用自动抢单' }
    }
    return { ready: false, message: '无法验证自动抢单状态，请检查后端和 MCP 服务' }
  }
}
