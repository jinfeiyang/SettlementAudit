<template>
  <div>
    <div class="toolbar">
      <el-select v-model="query.level" placeholder="全部级别" clearable style="width: 130px">
        <el-option label="高" :value="3" />
        <el-option label="中" :value="2" />
        <el-option label="低" :value="1" />
      </el-select>
      <el-select v-model="query.riskType" placeholder="全部风险点" clearable style="width: 140px">
        <el-option v-for="(label, value) in riskOptions" :key="value" :label="label" :value="value" />
      </el-select>
      <el-select v-model="query.issueType" placeholder="全部类型" clearable style="width: 140px">
        <el-option v-for="(label, value) in typeOptions" :key="value" :label="label" :value="value" />
      </el-select>
      <el-select v-model="query.reviewStatus" placeholder="全部状态" clearable style="width: 130px">
        <el-option label="待复核" value="PENDING" />
        <el-option label="已确认" value="CONFIRMED" />
        <el-option label="已驳回" value="REJECTED" />
      </el-select>
      <el-input
        v-model="query.keyword"
        placeholder="搜索疑点标题 / 明细"
        clearable
        style="width: 220px"
        @keyup.enter="reload"
      />
      <el-button type="primary" @click="reload">查询</el-button>
      <el-button @click="exportExcel">导出疑点清单</el-button>
      <el-button v-if="selection.length" @click="batchReview('CONFIRM')">
        批量确认（{{ selection.length }}）
      </el-button>
      <el-button v-if="selection.length" @click="batchReview('REJECT')">批量驳回</el-button>
    </div>

    <el-table
      ref="tableRef"
      v-loading="loading"
      :data="rows"
      empty-text="暂无疑点，请先执行自动核查"
      :height="tableHeight"
      @selection-change="(val: any[]) => (selection = val)"
    >
      <el-table-column type="selection" width="44" />
      <el-table-column label="级别" width="72">
        <template #default="{ row }">
          <el-tag :type="levelTag(row.level)" size="small" effect="dark">{{ row.levelName }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="风险点" width="92">
        <template #default="{ row }">
          <el-tag :type="riskTag(row.riskType)" size="small" effect="plain">{{ row.riskTypeName || '-' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="issueTypeName" label="类型" width="96" />
      <el-table-column prop="title" label="疑点标题" min-width="240" class-name="wrap-cell" />
      <el-table-column label="清单行号" width="88" align="center">
        <template #default="{ row }">
          <el-button v-if="row.rowNo" link type="primary" @click="locate(row)">{{ row.rowNo }}</el-button>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column prop="itemName" label="关联清单项" min-width="180" class-name="wrap-cell" />
      <el-table-column label="复核状态" width="96">
        <template #default="{ row }">
          <el-tag :type="reviewTag(row.reviewStatus)" size="small" effect="plain">
            {{ row.reviewStatusName }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="250" fixed="right" class-name="action-cell">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          <el-button link type="primary" @click="locate(row)">定位</el-button>
          <el-button
            v-if="figureRefOf(row)"
            link
            type="warning"
            title="定位到图纸上的对应图元"
            @click="locateFigure(row)"
          >定位图元</el-button>
          <span v-else class="action-disabled" title="图纸上未找到该材料的文字图元，无法定位">
            <el-button link disabled>定位图元</el-button>
          </span>
          <el-button link type="success" @click="review(row, 'CONFIRM')">确认</el-button>
          <el-button link type="danger" @click="review(row, 'REJECT')">驳回</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      class="pager"
      :current-page="query.page"
      :page-size="query.size"
      :total="total"
      layout="total, sizes, prev, pager, next, jumper"
      :page-sizes="[10, 20, 50]"
      @current-change="onPageChange"
      @size-change="onSizeChange"
    />

    <el-dialog v-model="detailVisible" :title="current?.title || '疑点详情'" width="70%" align-center>
      <template v-if="current">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="级别">
            <el-tag :type="levelTag(current.level)" size="small" effect="dark">{{ current.levelName }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="类型">{{ current.issueTypeName }}</el-descriptions-item>
          <el-descriptions-item label="命中规则">{{ current.ruleCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="复核状态">
            <el-tag :type="reviewTag(current.reviewStatus)" size="small">{{ current.reviewStatusName }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="清单行号">{{ current.rowNo ?? '-' }}</el-descriptions-item>
          <el-descriptions-item label="清单编号">{{ current.itemCode || '-' }}</el-descriptions-item>
          <el-descriptions-item label="清单名称" :span="2">{{ current.itemName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="工程量">
            {{ current.quantity ?? '-' }} {{ current.unit || '' }}
          </el-descriptions-item>
          <el-descriptions-item label="合价（元）">{{ money(current.totalPrice) }}</el-descriptions-item>
        </el-descriptions>

        <h4>确定性判定明细</h4>
        <p class="detail">{{ current.detail || '-' }}</p>

        <h4>AI 归因建议（仅建议，不作为结论）</h4>
        <el-alert
          v-if="current.aiNote"
          type="info"
          :closable="false"
          :title="`模型：${current.aiModel || '未知'}`"
          :description="current.aiNote"
        />
        <el-alert
          v-else-if="aiErrorInfo"
          :type="aiErrorInfo.type"
          :closable="false"
          :title="`未生成 AI 归因：${aiErrorInfo.title}`"
          :description="aiErrorInfo.desc"
        />
        <el-empty
          v-else
          description="该疑点为历史数据（未记录 AI 归因状态），重新核查后可生成；下方确定性依据仍可核对"
          :image-size="60"
        />

        <h4>参考依据（确定性核算出处）</h4>
        <div v-if="evidences.length" class="evidences">
          <div v-for="ev in evidences" :key="`${ev.type}-${ev.code}`" class="evidence">
            <el-tag size="small" effect="plain" :type="evidenceTag(ev.type)">
              {{ evidenceTypeName(ev.type) }}
            </el-tag>
            <span class="ev-code">{{ ev.code }}</span>
            <span class="ev-name">{{ ev.name }}</span>
            <span v-if="ev.note" class="ev-note">{{ ev.note }}</span>
            <el-tag v-if="ev.aiCited" size="small" type="primary">AI 引用</el-tag>
            <el-button
              v-if="ev.type === 'QUOTA' || ev.type === 'FEE'"
              link
              type="primary"
              size="small"
              @click="gotoRule(ev)"
            >
              查看规则
            </el-button>
          </div>
        </div>
        <el-empty v-else description="该疑点为历史数据，重新核查后会带出依据" :image-size="60" />

        <h4>复核意见</h4>
        <el-input v-model="comment" type="textarea" :rows="3" placeholder="填写复核意见（选填）" />
        <div class="drawer-actions">
          <el-button type="success" @click="review(current, 'CONFIRM')">确认疑点</el-button>
          <el-button type="danger" @click="review(current, 'REJECT')">驳回疑点</el-button>
          <el-button @click="locate(current)">
            {{ current.refType === 'SEGMENT_GROUP' ? '回溯定位施工光缆' : '回溯定位清单行' }}
          </el-button>
          <el-button v-if="figureRefOf(current)" type="warning" @click="locateFigure(current)">定位图元</el-button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type TableInstance } from 'element-plus'
import { issueApi, type IssueFigureRef, type IssueVO } from '@/api'
import { levelTag, money } from '@/utils/format'
import { useTableHeight } from '@/utils/useTableHeight'

/** refreshKey 由父组件在核查完成后自增，用来触发列表重载（Tab 已挂载时不会重新 onMounted） */
const props = defineProps<{
  projectId: number
  refreshKey?: number
  /** 从核查概览卡片跳转过来的筛选条件 */
  filter?: { level?: number; reviewStatus?: string }
}>()
const emit = defineEmits<{
  (e: 'locate', rowNo?: number): void
  (e: 'locate-dup', group: number): void
  (e: 'locate-figure', figure: IssueFigureRef): void
  (e: 'changed'): void
}>()

function figureRefOf(row: IssueVO | null | undefined): IssueFigureRef | null {
  if (!row?.figureRef) return null
  try {
    const ref = JSON.parse(row.figureRef) as IssueFigureRef
    // 人工关联只到「页」，没有精确图元框，有整页范围也能定位
    return ref?.fileId && ref.entityId && (ref.bbox || ref.frameBBox) ? ref : null
  } catch {
    return null
  }
}

function locateFigure(row: IssueVO) {
  const ref = figureRefOf(row)
  if (!ref) return
  detailVisible.value = false
  emit('locate-figure', ref)
}

const typeOptions: Record<string, string> = {
  QUOTA_MISMATCH: '定额套用',
  FEE_ERROR: '取费核查',
  QTY_ERROR: '工程量/合价',
  DUP_CHARGE: '重复计费',
  DRAWING_MISMATCH: '图纸核对',
  OTHER: '其他',
}

/** 风险点：与后端 Dict.RISK_* 一一对应 */
const riskOptions: Record<string, string> = {
  DEVIATION: '偏差',
  WRONG_QUOTA: '错套',
  MISSING_QUOTA: '漏套',
  DUPLICATE: '重复计费',
  FEE_RULE: '取费规则',
  DRAWING: '图纸不符',
  DATA_INVALID: '数据异常',
}

function riskTag(risk?: string): 'danger' | 'warning' | 'info' {
  if (risk === 'DEVIATION' || risk === 'WRONG_QUOTA') {
    return 'danger'
  }
  if (risk === 'DUPLICATE' || risk === 'MISSING_QUOTA') {
    return 'warning'
  }
  return 'info'
}

const rows = ref<IssueVO[]>([])
const total = ref(0)
const loading = ref(false)
/** 表格高度跟随窗口，50 条/页时也不会撑出可视区域 */
const tableRef = ref<TableInstance>()
const tableHeight = useTableHeight(tableRef)
const selection = ref<IssueVO[]>([])
const detailVisible = ref(false)
const current = ref<IssueVO>()

/** AI 归因失败原因码 → 展示文案（与后端 issue.ai_error 的前缀对应） */
function aiErrorMeta(raw: string): { type: 'warning' | 'error' | 'info'; title: string; desc: string } {
  const separator = raw.indexOf(':')
  const code = (separator >= 0 ? raw.slice(0, separator) : raw).trim()
  const message = separator >= 0 ? raw.slice(separator + 1).trim() : ''
  const detail = (fallback: string) => (message ? `${message}；${fallback}` : fallback)
  switch (code) {
    case 'AI_DISABLED':
      return {
        type: 'info',
        title: 'AI 归因未开启',
        desc: detail('在页面右上角打开「AI 归因」开关后重新执行核查即可生成。'),
      }
    case 'LLM_NOT_CONFIGURED':
      return {
        type: 'warning',
        title: '大模型未配置',
        desc: detail('AI 服务可达，但未配置 AI_LLM_BASE_URL / AI_LLM_API_KEY，请联系管理员配置后重新核查。'),
      }
    case 'SERVICE_UNAVAILABLE':
      return {
        type: 'warning',
        title: 'AI 服务不可达',
        desc: detail('请检查 preaudit-ai 服务运行状态与网络连通性后重新核查。'),
      }
    case 'AI_SERVICE_DISABLED':
      return {
        type: 'info',
        title: 'AI 服务未启用',
        desc: detail('后端配置 AI_SERVICE_ENABLED=false，如需归因请开启该配置。'),
      }
    case 'BUDGET_EXCEEDED':
      return {
        type: 'info',
        title: '超出单次归因上限',
        desc: detail('单次核查仅对前 50 条疑点生成归因，本条可先复核，或减少疑点后重新核查。'),
      }
    case 'EMPTY_RESPONSE':
      return { type: 'warning', title: '模型返回为空', desc: detail('可稍后重新核查重试。') }
    case 'RATE_LIMITED':
      return {
        type: 'warning',
        title: '大模型网关限流',
        desc: detail('触发模型网关 429 限流，稍后重新核查即可；已生成的归因不受影响。'),
      }
    case 'CALL_FAILED':
      return { type: 'warning', title: 'AI 调用失败', desc: detail('请查看服务端日志排查模型侧异常。') }
    default:
      return { type: 'warning', title: code || '未知原因', desc: message || '请查看服务端日志排查。' }
  }
}

const aiErrorInfo = computed(() => (current.value?.aiError ? aiErrorMeta(current.value.aiError) : null))
const comment = ref('')
const query = reactive<any>({
  level: undefined, riskType: '', issueType: '', reviewStatus: '', keyword: '', page: 1, size: 20,
})
const router = useRouter()

/** 归因依据（后端确定性构造）：清单行/定额子目/取费规则/判定口径 */
interface IssueEvidence {
  type: string
  code: string
  name: string
  note?: string
  source?: string
  aiCited?: boolean
}

const evidences = computed<IssueEvidence[]>(() => {
  if (!current.value?.aiReferences) {
    return []
  }
  try {
    const parsed = JSON.parse(current.value.aiReferences)
    return Array.isArray(parsed) ? parsed : []
  } catch {
    return []
  }
})

function evidenceTypeName(type: string): string {
  const names: Record<string, string> = {
    BOQ_ROW: '清单行',
    QUOTA: '定额子目',
    FEE: '取费规则',
    RULE: '判定口径',
  }
  return names[type] || type
}

function evidenceTag(type: string): 'primary' | 'success' | 'info' | 'warning' | 'danger' {
  const tags: Record<string, 'primary' | 'success' | 'info' | 'warning' | 'danger'> = {
    BOQ_ROW: 'info',
    QUOTA: 'success',
    FEE: 'warning',
    RULE: 'primary',
  }
  return tags[type] || 'info'
}

/** 定额/取费依据直接带到规则库并回填关键字，方便核对口径 */
function gotoRule(ev: IssueEvidence) {
  router.push({
    path: '/rules',
    query: { tab: ev.type === 'FEE' ? 'fee' : 'quota', keyword: ev.code },
  })
}

function reviewTag(status: string): 'success' | 'danger' | 'warning' {
  if (status === 'CONFIRMED') {
    return 'success'
  }
  return status === 'REJECTED' ? 'danger' : 'warning'
}

async function reload() {
  loading.value = true
  try {
    const res = await issueApi.page({ ...query, projectId: props.projectId })
    rows.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}

function onPageChange(page: number) {
  query.page = page
  reload()
}

function onSizeChange(size: number) {
  query.size = size
  query.page = 1
  reload()
}

function openDetail(row: IssueVO) {
  current.value = row
  comment.value = row.reviewComment || ''
  detailVisible.value = true
}

function locate(row: IssueVO) {
  // 重复计费来自表七逐段明细，refValue 是重复组号：应回施工光缆并展开该组，不能当清单行号
  if (row.refType === 'SEGMENT_GROUP') {
    const group = Number(row.refValue)
    if (!group) {
      ElMessage.warning('该疑点没有记录重复组号')
      return
    }
    detailVisible.value = false
    emit('locate-dup', group)
    return
  }
  // 项目级疑点（如混合计价取费口径提示）没有对应清单行，跳过去也只会看到一张无关清单
  if (!row.rowNo) {
    ElMessage.warning('该疑点是项目级问题，没有对应的清单行')
    return
  }
  detailVisible.value = false
  emit('locate', row.rowNo)
}

async function review(row: IssueVO, action: 'CONFIRM' | 'REJECT') {
  await issueApi.review(row.id, { action, comment: comment.value })
  ElMessage.success(action === 'CONFIRM' ? '已确认' : '已驳回')
  detailVisible.value = false
  await reload()
  emit('changed')
}

async function batchReview(action: 'CONFIRM' | 'REJECT') {
  const ids = selection.value.map((item) => item.id)
  const count = await issueApi.batchReview({ ids, action })
  ElMessage.success(`已处理 ${count} 条`)
  await reload()
  emit('changed')
}

function exportExcel() {
  const params: Record<string, unknown> = { projectId: props.projectId }
  if (query.level) {
    params.level = query.level
  }
  if (query.riskType) {
    params.riskType = query.riskType
  }
  if (query.issueType) {
    params.issueType = query.issueType
  }
  if (query.reviewStatus) {
    params.reviewStatus = query.reviewStatus
  }
  if (query.keyword) {
    params.keyword = query.keyword
  }
  issueApi.export(params)
}

onMounted(reload)
watch(() => props.refreshKey, () => {
  // 核查会清空并重算疑点，条数变少时当前页可能越界，回到第一页再拉
  query.page = 1
  selection.value = []
  reload()
})
watch(() => props.filter, (filter) => {
  if (!filter) {
    return
  }
  // 概览点进来的条件就是本次的唯一口径，避免上一次手输的类型/关键词把结果过滤空
  query.level = filter.level ?? undefined
  query.reviewStatus = filter.reviewStatus ?? ''
  query.issueType = ''
  query.riskType = ''
  query.keyword = ''
  query.page = 1
  selection.value = []
  reload()
}, { immediate: true })
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
.detail {
  color: #303133;
  line-height: 1.7;
  white-space: pre-wrap;
}
.drawer-actions {
  margin-top: 16px;
  display: flex;
  gap: 8px;
}
.evidences {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.evidence {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
  padding: 6px 10px;
  background: #f5f7fa;
  border-radius: 4px;
  font-size: 13px;
}
.ev-code {
  color: #303133;
  font-weight: 600;
}
.ev-name {
  color: #303133;
}
.ev-note {
  color: #909399;
}
h4 {
  margin: 18px 0 8px;
}
/* 疑点标题、关联清单项多是长中文，省略号截断后核对时看不全，统一换行完整展示 */
:deep(.el-table .cell) {
  white-space: normal;
  word-break: break-all;
  line-height: 1.45;
}
:deep(.wrap-cell .cell) {
  padding: 6px 10px;
}
/* 操作列固定一行展示：按钮不换行，间距由 gap 控制，避免加一个「定位图元」就折成两行 */
:deep(.action-cell .cell) {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 6px 8px;
  white-space: nowrap;
}
:deep(.action-cell .el-button + .el-button) {
  margin-left: 0;
}
.action-disabled {
  display: inline-flex;
}
</style>
