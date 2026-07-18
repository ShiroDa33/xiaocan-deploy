<script setup lang="ts">
import { inject, onMounted, reactive, ref } from 'vue'
import { Check, Delete, Key, Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import api, { getHttpStatus } from '../api'

interface XiaocanConfigResponse {
  configured?: boolean
  hasCredentials?: boolean
  hasToken?: boolean
  tokenMasked?: string | null
  userId?: number | null
  silkId?: number | null
  cityCode?: number | null
  latitude?: number | null
  longitude?: number | null
  enabled?: boolean
  updatedAt?: string | null
}

interface XiaocanOrderSummary {
  promotionOrderId: number
  orderIdStr?: string | null
  storeName?: string | null
  status?: number | string | null
  statusText?: string | null
  createTime?: number | string | null
  createdAt?: string | null
  orderAmount?: number | null
  cashbackAmount?: number | null
  promotionId?: number | null
  platform?: number | null
}

interface XiaocanOrdersResponse {
  success: boolean
  configured: boolean
  authenticated: boolean
  autoGrabAuthorized?: boolean | null
  autoGrabBlockReason?: string | null
  code?: string | null
  message?: string | null
  source?: string | null
  total?: number
  orders?: XiaocanOrderSummary[]
}

const authState = inject<{
  isAuthenticated: { value: boolean }
  setAuthenticated: () => void
  waitForAuth: () => Promise<void>
}>('authState')!

const formRef = ref<FormInstance>()
const loading = ref(false)
const saving = ref(false)
const deleting = ref(false)
const configured = ref(false)
const tokenMasked = ref('')
const updatedAt = ref('')
const ordersLoading = ref(false)
const ordersQueried = ref(false)
const ordersError = ref('')
const recentOrders = ref<XiaocanOrderSummary[]>([])
const orderTotal = ref(0)
const orderAccountConfigured = ref(false)
const orderAuthenticated = ref<boolean | null>(null)
const orderAutoGrabAuthorized = ref<boolean | null>(null)
const orderAutoGrabBlockReason = ref('')
const ordersCode = ref('')
const ordersMessage = ref('')

const form = reactive({
  token: '',
  userId: undefined as number | undefined,
  silkId: undefined as number | undefined,
  // Optional fallback for direct MCP calls. Monitor locations take priority.
  cityCode: undefined as number | undefined,
  latitude: undefined as number | undefined,
  longitude: undefined as number | undefined,
  enabled: true,
})

const positiveIntegerRule = (label: string) => ({
  validator: (_rule: unknown, value: number | undefined, callback: (error?: Error) => void) => {
    if (!Number.isInteger(value) || Number(value) <= 0) {
      callback(new Error(`请输入有效的${label}`))
      return
    }
    callback()
  },
  trigger: 'blur',
})

const rules: FormRules = {
  token: [
    {
      validator: (_rule, value: string, callback) => {
        if (!configured.value && !value?.trim()) {
          callback(new Error('请输入 Token（X-Sivir）'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
  userId: [positiveIntegerRule('用户 ID')],
  silkId: [positiveIntegerRule('设备 ID')],
  cityCode: [
    {
      validator: (_rule: unknown, value: number | undefined, callback: (error?: Error) => void) => {
        if (value !== undefined && value !== null && (!Number.isInteger(value) || value <= 0)) {
          callback(new Error('城市码必须是正整数'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
  latitude: [
    {
      validator: (_rule, value: number | undefined, callback) => {
        if (value !== undefined && value !== null && (value < -90 || value > 90)) {
          callback(new Error('纬度应在 -90 到 90 之间'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
  longitude: [
    {
      validator: (_rule, value: number | undefined, callback) => {
        if (value !== undefined && value !== null && (value < -180 || value > 180)) {
          callback(new Error('经度应在 -180 到 180 之间'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
}

function applyConfig(data: XiaocanConfigResponse) {
  configured.value = Boolean(data.configured ?? data.hasCredentials ?? data.hasToken)
  tokenMasked.value = data.tokenMasked || ''
  updatedAt.value = data.updatedAt || ''
  form.token = ''
  form.userId = data.userId ?? undefined
  form.silkId = data.silkId ?? undefined
  form.cityCode = data.cityCode ?? undefined
  form.latitude = data.latitude ?? undefined
  form.longitude = data.longitude ?? undefined
  // A first credential save should be usable immediately; the switch remains
  // available for users who want to keep the account disabled.
  form.enabled = data.enabled ?? true
  formRef.value?.clearValidate()
}

async function loadConfig() {
  loading.value = true
  try {
    const response = await api.get('/api/xiaocan/config')
    applyConfig(response.data.data || {})
  } catch {
    configured.value = false
  } finally {
    loading.value = false
  }
}

function resetOrders() {
  ordersQueried.value = false
  ordersError.value = ''
  recentOrders.value = []
  orderTotal.value = 0
  orderAccountConfigured.value = false
  orderAuthenticated.value = null
  orderAutoGrabAuthorized.value = null
  orderAutoGrabBlockReason.value = ''
  ordersCode.value = ''
  ordersMessage.value = ''
}

function getOrdersRequestError(error: unknown) {
  const status = getHttpStatus(error)
  if (status !== undefined) {
    if (status === 401) {
      return '本站登录状态已失效，请重新登录后再查询'
    }
    if (status === 503) {
      return '小蚕查询服务暂不可用，请检查 MCP 服务是否已启动'
    }
  }
  if (error instanceof Error && error.message) {
    return error.message
  }
  return '最近订单查询失败，请稍后重试'
}

function resolveOrderAuthentication(data: Partial<XiaocanOrdersResponse>) {
  if (data.success === true || data.authenticated === true) {
    return true
  }
  // The backend uses false as the default for non-auth failures too. Only the
  // explicit upstream rejection proves that the saved Xiaocan token is bad.
  if (data.code === 'XIAOCAN_AUTH_INVALID') {
    return false
  }
  return null
}

function formatAutoGrabBlockReason(reason: string) {
  switch (reason) {
    case 'OWNER_ALLOWLIST_EMPTY':
      return '后端尚未配置自动抢单用户白名单；订单查询可用，但自动抢单不会执行。'
    case 'OWNER_USER_MISMATCH':
      return '当前登录用户不在后端自动抢单白名单中；订单查询可用，但自动抢单不会执行。'
    default:
      return reason ? `自动抢单当前不可用：${reason}` : ''
  }
}

async function loadRecentOrders() {
  ordersLoading.value = true
  ordersQueried.value = true
  ordersError.value = ''
  try {
    const response = await api.get('/api/xiaocan/orders', undefined, { suppressGlobalError: true })
    const data = (response.data.data || {}) as Partial<XiaocanOrdersResponse>
    const responseOrders = Array.isArray(data.orders) ? data.orders : null
    const malformedSuccess = data.success === true && (
      responseOrders === null
      || data.configured !== true
      || data.authenticated !== true
      || typeof data.total !== 'number'
    )
    recentOrders.value = responseOrders ?? []
    orderTotal.value = typeof data.total === 'number' ? data.total : recentOrders.value.length
    orderAccountConfigured.value = data.configured ?? configured.value
    orderAuthenticated.value = malformedSuccess ? null : resolveOrderAuthentication(data)
    orderAutoGrabAuthorized.value = malformedSuccess ? null : (data.autoGrabAuthorized ?? null)
    orderAutoGrabBlockReason.value = malformedSuccess ? '' : (data.autoGrabBlockReason || '')
    ordersCode.value = data.code || ''
    ordersMessage.value = data.message || ''
    if (malformedSuccess) {
      ordersError.value = '订单查询响应格式异常，请稍后重试'
    } else if (data.success !== true) {
      ordersError.value = data.message || (
        data.success === false
          ? '小蚕账号验证失败，请检查当前配置'
          : '订单查询响应格式异常，请稍后重试'
      )
    }
  } catch (error: unknown) {
    recentOrders.value = []
    orderTotal.value = 0
    orderAccountConfigured.value = configured.value
    // HTTP 401 here is the Java application's session boundary. Only an
    // XIAOCAN_AUTH_INVALID diagnostic returned in the response data proves
    // that the saved Xiaocan credential itself was rejected.
    orderAuthenticated.value = null
    orderAutoGrabAuthorized.value = null
    orderAutoGrabBlockReason.value = ''
    ordersCode.value = ''
    ordersError.value = getOrdersRequestError(error)
  } finally {
    ordersLoading.value = false
  }
}

function formatOrderTime(order: XiaocanOrderSummary) {
  const rawValue = order.createdAt ?? order.createTime
  if (rawValue === undefined || rawValue === null || rawValue === '') {
    return '-'
  }

  let date: Date
  if (typeof rawValue === 'number') {
    date = new Date(rawValue < 1_000_000_000_000 ? rawValue * 1000 : rawValue)
  } else if (/^\d+$/.test(rawValue)) {
    const timestamp = Number(rawValue)
    date = new Date(timestamp < 1_000_000_000_000 ? timestamp * 1000 : timestamp)
  } else {
    date = new Date(rawValue)
  }

  if (Number.isNaN(date.getTime())) {
    return String(rawValue)
  }
  return date.toLocaleString('zh-CN', { hour12: false })
}

function formatAmount(value?: number | null) {
  return typeof value === 'number' && Number.isFinite(value) ? `¥${value.toFixed(2)}` : '-'
}

function formatOrderStatus(order: XiaocanOrderSummary) {
  if (order.statusText) {
    return order.statusText
  }
  return order.status === undefined || order.status === null ? '-' : `状态 ${order.status}`
}

function formatPlatform(platform?: number | null) {
  return ({ 1: '美团', 2: '饿了么', 3: '京东' } as Record<number, string>)[Number(platform)] || ''
}

async function saveConfig() {
  try {
    await formRef.value?.validate()
  } catch {
    return
  }

  saving.value = true
  try {
    const payload: Record<string, string | number | boolean> = {
      userId: Number(form.userId),
      silkId: Number(form.silkId),
      enabled: form.enabled,
    }
    if (form.cityCode !== undefined && form.cityCode !== null) {
      payload.cityCode = Number(form.cityCode)
    }
    if (form.latitude !== undefined && form.latitude !== null) {
      payload.latitude = Number(form.latitude)
    }
    if (form.longitude !== undefined && form.longitude !== null) {
      payload.longitude = Number(form.longitude)
    }
    const token = form.token.trim()
    if (token) {
      payload.token = token
    }

    await api.put('/api/xiaocan/config', payload)
    ElMessage.success('小蚕配置已保存')
    await loadConfig()
    await loadRecentOrders()
  } catch {
    ElMessage.error('小蚕配置保存失败，请检查输入和服务状态')
  } finally {
    saving.value = false
  }
}

async function deleteConfig() {
  try {
    await ElMessageBox.confirm(
      '删除后自动抢单将不可用，确定清除当前小蚕配置吗？',
      '清除小蚕配置',
      {
        confirmButtonText: '清除',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }

  deleting.value = true
  try {
    await api.delete('/api/xiaocan/config')
    ElMessage.success('小蚕配置已清除')
    applyConfig({ hasToken: false, enabled: false })
    resetOrders()
  } catch {
    ElMessage.error('小蚕配置清除失败，请检查服务状态')
  } finally {
    deleting.value = false
  }
}

onMounted(async () => {
  await authState?.waitForAuth()
  await loadConfig()
})
</script>

<template>
  <main class="config-page">
    <header class="page-header">
      <div>
        <h1>小蚕配置</h1>
        <p>抢单账号凭据</p>
      </div>
      <div class="header-status">
        <el-tag :type="configured ? 'success' : 'warning'" effect="plain">
          {{ configured ? '凭据已配置' : '凭据未配置' }}
        </el-tag>
        <el-tag :type="!configured ? 'warning' : form.enabled ? 'success' : 'info'" effect="plain">
          {{ !configured ? '待配置' : form.enabled ? '账号已启用' : '账号已停用' }}
        </el-tag>
      </div>
    </header>

    <section class="config-panel" v-loading="loading">
      <div v-if="configured" class="current-status">
        <div>
          <span class="status-label">当前 Token</span>
          <code>{{ tokenMasked || '已安全保存' }}</code>
        </div>
        <div v-if="updatedAt">
          <span class="status-label">更新时间</span>
          <span>{{ updatedAt }}</span>
        </div>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        class="credential-form"
        @submit.prevent
      >
        <el-form-item label="小蚕接口 Token（X-Sivir，非本站登录 Token）" prop="token">
          <el-input
            v-model="form.token"
            type="password"
            show-password
            clearable
            autocomplete="new-password"
            :placeholder="configured ? '留空则保留当前 Token' : '请输入 X-Sivir Token'"
          >
            <template #prefix><el-icon><Key /></el-icon></template>
          </el-input>
        </el-form-item>

        <div class="field-grid">
          <el-form-item label="小蚕用户 ID（X-Vayne）" prop="userId">
            <el-input-number
              v-model="form.userId"
              :min="1"
              :step="1"
              :precision="0"
              controls-position="right"
            />
          </el-form-item>

          <el-form-item label="设备 ID（x-Teemo）" prop="silkId">
            <el-input-number
              v-model="form.silkId"
              :min="1"
              :step="1"
              :precision="0"
              controls-position="right"
            />
          </el-form-item>

          <el-form-item label="城市码（X-City）" prop="cityCode">
            <el-input-number
              v-model="form.cityCode"
              :min="1"
              :step="1"
              :precision="0"
              controls-position="right"
              placeholder="可选，监控地址城市优先"
            />
          </el-form-item>

          <el-form-item label="默认纬度" prop="latitude">
            <el-input-number
              v-model="form.latitude"
              :min="-90"
              :max="90"
              :step="0.000001"
              :precision="6"
              controls-position="right"
            />
          </el-form-item>

          <el-form-item label="默认经度" prop="longitude">
            <el-input-number
              v-model="form.longitude"
              :min="-180"
              :max="180"
              :step="0.000001"
              :precision="6"
              controls-position="right"
            />
          </el-form-item>
        </div>

        <el-form-item label="自动抢单总开关">
          <el-switch
            v-model="form.enabled"
            active-text="启用"
            inactive-text="停用"
          />
        </el-form-item>
      </el-form>

      <div class="form-actions">
        <el-button
          v-if="configured"
          type="danger"
          plain
          :icon="Delete"
          :loading="deleting"
          :disabled="saving"
          @click="deleteConfig"
        >
          清除配置
        </el-button>
        <el-button :icon="Refresh" :disabled="saving" @click="loadConfig">重新加载</el-button>
        <el-button type="primary" :icon="Check" :loading="saving" @click="saveConfig">
          保存配置
        </el-button>
      </div>
    </section>

    <section class="orders-panel">
      <div class="orders-header">
        <div>
          <h2>最近订单</h2>
          <p>查询小蚕订单可同时验证当前账号凭据是否有效</p>
        </div>
        <el-button
          type="primary"
          plain
          :icon="Refresh"
          :loading="ordersLoading"
          @click="loadRecentOrders"
        >
          {{ ordersQueried ? '重新查询' : '查询最近订单' }}
        </el-button>
      </div>

      <div v-if="ordersQueried && !ordersLoading" class="order-diagnostics">
        <el-tag :type="orderAccountConfigured ? 'success' : 'warning'" effect="plain">
          {{ orderAccountConfigured ? '账号已配置' : '账号未配置' }}
        </el-tag>
        <el-tag
          :type="orderAuthenticated === true ? 'success' : orderAuthenticated === false ? 'danger' : 'info'"
          effect="plain"
        >
          {{ orderAuthenticated === true ? '凭据有效' : orderAuthenticated === false ? '凭据无效' : '凭据未验证' }}
        </el-tag>
        <el-tag
          v-if="orderAutoGrabAuthorized !== null"
          :type="orderAutoGrabAuthorized ? 'success' : 'warning'"
          effect="plain"
        >
          {{ orderAutoGrabAuthorized ? '自动抢单已授权' : '自动抢单未授权' }}
        </el-tag>
        <code v-if="tokenMasked">Token {{ tokenMasked }}</code>
        <code v-if="ordersCode">诊断码 {{ ordersCode }}</code>
        <span v-if="ordersMessage && !ordersError" class="diagnostic-message">{{ ordersMessage }}</span>
      </div>

      <el-alert
        v-if="ordersQueried && !ordersLoading && !orderAutoGrabAuthorized && orderAutoGrabBlockReason"
        class="authorization-warning"
        type="warning"
        :closable="false"
        show-icon
        :title="formatAutoGrabBlockReason(orderAutoGrabBlockReason)"
      />

      <div class="orders-content" v-loading="ordersLoading">
        <el-result
          v-if="ordersError && !ordersLoading"
          icon="error"
          title="订单查询失败"
          :sub-title="ordersError"
        >
          <template #extra>
            <el-button type="primary" :icon="Refresh" @click="loadRecentOrders">重试</el-button>
          </template>
        </el-result>

        <el-empty
          v-else-if="!ordersQueried && !ordersLoading"
          description="保存配置后，点击查询以验证凭据并查看订单"
        />

        <el-empty
          v-else-if="!ordersLoading && recentOrders.length === 0"
          description="凭据验证成功，当前没有最近订单"
        />

        <el-table v-else-if="recentOrders.length > 0" :data="recentOrders" stripe>
          <el-table-column label="小蚕订单号" min-width="190">
            <template #default="{ row }">
              <div class="order-primary">{{ row.promotionOrderId }}</div>
              <div v-if="row.orderIdStr" class="order-secondary">关联单号 {{ row.orderIdStr }}</div>
            </template>
          </el-table-column>
          <el-table-column label="门店 / 活动" min-width="190">
            <template #default="{ row }">
              <div class="order-primary">{{ row.storeName || '未知门店' }}</div>
              <div class="order-secondary">
                <span v-if="row.promotionId">活动 {{ row.promotionId }}</span>
                <span v-if="formatPlatform(row.platform)">{{ formatPlatform(row.platform) }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="状态" min-width="100">
            <template #default="{ row }">
              <el-tag type="info" effect="plain" size="small">{{ formatOrderStatus(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="订单金额" min-width="105" align="right">
            <template #default="{ row }">{{ formatAmount(row.orderAmount) }}</template>
          </el-table-column>
          <el-table-column label="预计返现" min-width="105" align="right">
            <template #default="{ row }">{{ formatAmount(row.cashbackAmount) }}</template>
          </el-table-column>
          <el-table-column label="创建时间" min-width="170">
            <template #default="{ row }">{{ formatOrderTime(row) }}</template>
          </el-table-column>
        </el-table>
      </div>

      <div v-if="recentOrders.length > 0" class="orders-summary">
        共 {{ orderTotal }} 条，当前展示 {{ recentOrders.length }} 条
      </div>
    </section>
  </main>
</template>

<style scoped>
.config-page {
  width: 100%;
  max-width: 880px;
  margin: 0 auto;
  padding: 8px 0 28px;
  box-sizing: border-box;
}

.page-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 16px;
  color: #fff;
}

.page-header h1 {
  margin: 0;
  font-size: 24px;
  font-weight: 650;
}

.page-header p {
  margin: 2px 0 0;
  color: rgba(255, 255, 255, 0.76);
  font-size: 14px;
}

.header-status {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.config-panel {
  min-width: 0;
  padding: 24px;
  border: 1px solid #e4e7ed;
  border-radius: 8px;
  background: #fff;
  box-shadow: 0 4px 16px rgba(31, 41, 55, 0.08);
  box-sizing: border-box;
}

.orders-panel {
  min-width: 0;
  margin-top: 16px;
  padding: 24px;
  border: 1px solid #e4e7ed;
  border-radius: 8px;
  background: #fff;
  box-shadow: 0 4px 16px rgba(31, 41, 55, 0.08);
  box-sizing: border-box;
}

.orders-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  margin-bottom: 18px;
}

.orders-header h2 {
  margin: 0;
  color: #182230;
  font-size: 18px;
  font-weight: 650;
}

.orders-header p {
  margin: 3px 0 0;
  color: #667085;
  font-size: 13px;
}

.order-diagnostics {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 32px;
  margin-bottom: 14px;
  padding: 8px 10px;
  border-left: 3px solid #409eff;
  background: #f5f8fc;
  flex-wrap: wrap;
}

.order-diagnostics code {
  color: #344054;
  overflow-wrap: anywhere;
}

.diagnostic-message {
  color: #475467;
  font-size: 13px;
}

.orders-content {
  min-height: 150px;
}

.authorization-warning {
  margin-bottom: 14px;
}

.orders-content :deep(.el-result) {
  padding: 18px 0;
}

.orders-content :deep(.el-empty) {
  padding: 20px 0;
}

.order-primary {
  color: #182230;
  font-weight: 500;
}

.order-secondary {
  display: flex;
  gap: 8px;
  margin-top: 2px;
  color: #98a2b3;
  font-size: 12px;
}

.orders-summary {
  margin-top: 10px;
  color: #98a2b3;
  font-size: 12px;
  text-align: right;
}

.current-status {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 22px;
  padding: 14px 16px;
  border-left: 3px solid #22a06b;
  background: #f5f8f7;
  color: #344054;
  font-size: 14px;
}

.current-status > div {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.current-status code {
  overflow-wrap: anywhere;
  color: #182230;
}

.status-label {
  color: #667085;
  font-size: 12px;
}

.credential-form {
  max-width: 720px;
}

.field-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.field-grid :deep(.el-input-number) {
  width: 100%;
}

.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 4px;
}

@media (max-width: 768px) {
  .config-page {
    padding-bottom: 16px;
  }

  .page-header h1 {
    font-size: 20px;
  }

  .page-header {
    align-items: flex-start;
    flex-direction: column;
    gap: 10px;
  }

  .header-status {
    justify-content: flex-start;
    width: 100%;
  }

  .config-panel {
    padding: 18px 14px;
  }

  .orders-panel {
    padding: 18px 14px;
  }

  .orders-header {
    align-items: stretch;
    flex-direction: column;
    gap: 12px;
  }

  .orders-header .el-button {
    width: 100%;
    margin: 0;
  }

  .current-status,
  .field-grid {
    grid-template-columns: 1fr;
  }

  .form-actions {
    display: grid;
    grid-template-columns: 1fr;
    gap: 8px;
  }

  .form-actions .el-button {
    width: 100%;
    margin: 0;
  }
}
</style>
