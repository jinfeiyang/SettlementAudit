<template>
  <div v-loading="loading">
    <el-page-header :content="project?.projectName || '预审作业'" @back="router.push('/projects')">
      <template #extra>
        <div class="actions">
          <el-button @click="loadAll">刷新</el-button>
          <el-button
            type="primary"
            :loading="checking"
            :disabled="!overview || overview.boqCount === 0 || project?.status === 'ARCHIVED'"
            @click="startCheck"
          >
            {{ checking ? `核查中 ${progress}%` : '发起自动核查' }}
          </el-button>
          <el-button
            :disabled="!overview || overview.issueTotal === 0 || project?.status === 'ARCHIVED'"
            @click="generateReport"
          >
            生成报告初稿
          </el-button>
          <el-button v-if="project?.status === 'REPORTED'" @click="archive">归档项目</el-button>
        </div>
      </template>
    </el-page-header>

    <el-descriptions :column="4" border class="meta">
      <el-descriptions-item label="项目编号">{{ project?.projectNo || '-' }}</el-descriptions-item>
      <el-descriptions-item label="工程类型">{{ project?.engTypeName || '-' }}</el-descriptions-item>
      <el-descriptions-item label="项目经理">{{ project?.projectManager || '-' }}</el-descriptions-item>
      <el-descriptions-item label="地市">{{ project?.city || '-' }}</el-descriptions-item>

      <!-- 合同/订单编号较长，各占两列，避免被挤到看不全 -->
      <el-descriptions-item label="合同编号" :span="2">{{ project?.contractNo || '-' }}</el-descriptions-item>
      <el-descriptions-item label="订单编号" :span="2">{{ project?.orderNo || '-' }}</el-descriptions-item>
      <el-descriptions-item label="施工单位" :span="2">{{ project?.builderUnit || '-' }}</el-descriptions-item>
      <el-descriptions-item label="监理单位" :span="2">{{ project?.supervisorUnit || '-' }}</el-descriptions-item>

      <el-descriptions-item label="施工费（元）">{{ money(project?.constructionFee) }}</el-descriptions-item>
      <el-descriptions-item label="结算送审金额（元）">{{ money(overview?.settleAmount) }}</el-descriptions-item>
      <el-descriptions-item label="清单项数">{{ overview?.boqCount ?? 0 }}</el-descriptions-item>
      <el-descriptions-item label="清单合计（元）">{{ money(overview?.boqTotal) }}</el-descriptions-item>

      <el-descriptions-item label="状态">
        <el-tag :type="statusTag(project?.status)" size="small">{{ project?.statusName }}</el-tag>
      </el-descriptions-item>
      <el-descriptions-item label="最近核查">{{ datetime(overview?.lastCheckTime) }}</el-descriptions-item>
      <el-descriptions-item label="创建时间">{{ datetime(project?.createTime) }}</el-descriptions-item>
      <el-descriptions-item label="备注">{{ project?.remark || '-' }}</el-descriptions-item>
    </el-descriptions>

    <el-tabs v-model="tab" class="tabs">
      <el-tab-pane label="核查概览" name="overview">
        <OverviewPanel :overview="overview" @go="tab = $event" @issue-filter="onIssueFilter" />
      </el-tab-pane>
      <el-tab-pane :label="`资料与解析 (${overview?.fileCount ?? 0})`" name="files">
        <FilePanel :project-id="numberId" @changed="refreshOverview" @go="tab = $event" />
      </el-tab-pane>
      <el-tab-pane :label="`施工光缆 (${cableCount})`" name="construction-cable">
        <ConstructionCablePanel
          :project-id="numberId"
          :refresh-key="dataVersion"
          :focus-dup-group="dupFocus"
          @count="cableCount = $event"
          @focus-done="dupFocus = undefined"
          @locate-boq="onLocate"
          @go-boq="tab = 'boq'"
          @changed="refreshOverview"
        />
      </el-tab-pane>
      <el-tab-pane :label="`工程量清单 (${overview?.boqCount ?? 0})`" name="boq">
        <BoqPanel
          :project-id="numberId"
          :highlight-row="highlightRow"
          :refresh-key="dataVersion"
          @changed="refreshOverview"
          @go="tab = $event"
          @clear-highlight="highlightRow = undefined"
          @locate-drawing="onLocateDrawing"
        />
      </el-tab-pane>
      <el-tab-pane :label="`图纸清单 (${drawingCount})`" name="drawing-boq">
        <DrawingBoqPanel
          :project-id="numberId"
          :refresh-key="dataVersion"
          :focus="drawingFocus"
          @go="tab = $event"
          @count="drawingCount = $event"
          @changed="refreshOverview"
          @locate-boq="onLocate"
        />
      </el-tab-pane>
      <el-tab-pane label="人工结论" name="manual-conclusions">
        <ManualConclusionPanel
          :project-id="numberId"
          :refresh-key="dataVersion"
          @changed="refreshOverview"
        />
      </el-tab-pane>
      <el-tab-pane :label="`疑点复核 (${overview?.issueTotal ?? 0})`" name="issues">
        <IssuePanel
          :project-id="numberId"
          :refresh-key="dataVersion"
          :filter="issueFilter"
          @locate="onLocate"
          @locate-dup="onLocateDup"
          @locate-figure="onLocateFigure"
          @changed="refreshOverview"
        />
      </el-tab-pane>
      <el-tab-pane label="预审报告" name="report">
        <ReportPanel :project-id="numberId" :refresh-key="dataVersion" @changed="refreshOverview" />
      </el-tab-pane>
    </el-tabs>

    <!-- 疑点图元定位：复用图纸清单的预览（多页候选、材料规格、关联页），图元框只用于精确定位 -->
    <DrawingJump
      v-if="figureFocus && figureSources.length"
      :key="figureSeq"
      hide-trigger
      open-on-mount
      title-prefix="疑点图元定位"
      :sources="figureSources"
      :anchor="figureAnchor"
      :entity-id="figureFocus.entityId"
      :entity-bounds="figureFocus.bbox"
      :material="figureFocus.text || ''"
      :spec="figureFocus.spec || ''"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  checkApi, projectApi, reportApi, taskApi,
  type IssueFigureRef, type Overview, type ProjectVO,
} from '@/api'
import { datetime, money, statusTag } from '@/utils/format'
import OverviewPanel from './components/OverviewPanel.vue'
import FilePanel from './components/FilePanel.vue'
import BoqPanel from './components/BoqPanel.vue'
import ConstructionCablePanel from './components/ConstructionCablePanel.vue'
import DrawingBoqPanel from './components/DrawingBoqPanel.vue'
import ManualConclusionPanel from './components/ManualConclusionPanel.vue'
import IssuePanel from './components/IssuePanel.vue'
import ReportPanel from './components/ReportPanel.vue'
import DrawingJump from './components/DrawingJump.vue'
import type { DrawingSource } from './components/drawingCompare'

const route = useRoute()
const router = useRouter()
const id = route.params.id
const numberId = Number(id ?? 0)

const loading = ref(false)
const project = ref<ProjectVO>()
const overview = ref<Overview>()
const tab = ref<string>('overview')
const highlightRow = ref<number>()
/** 施工光缆段数（由面板异步加载后回传，用于 Tab 标题） */
const cableCount = ref(0)
/** 图纸清单行数（由面板异步汇总后回传，用于 Tab 标题） */
const drawingCount = ref(0)
/** 核查/生成报告完成后自增，通知已挂载的 Tab 面板重新取数（Tab 不销毁，不会重新 onMounted） */
const dataVersion = ref(0)
/** 从核查概览跳转时带给「疑点复核」的筛选条件 */
const issueFilter = ref<{ level?: number; reviewStatus?: string }>()

const checking = ref(false)
const progress = ref(0)
let timer: number | undefined

async function loadAll() {
  if (!numberId) {
    return
  }
  loading.value = true
  try {
    const [p, o] = await Promise.all([projectApi.get(numberId), projectApi.overview(numberId)])
    project.value = p
    overview.value = o
    // 顶部「刷新」也要通知已挂载的工程量清单/图纸清单等 Tab 重新取数并重算匹配
    dataVersion.value += 1
  } finally {
    loading.value = false
  }
}

async function refreshOverview() {
  if (!numberId) {
    return
  }
  overview.value = await projectApi.overview(numberId)
  project.value = await projectApi.get(numberId)
  // 资料上传/解析完成后，通知图纸清单等 Tab 重新加载并重算图纸-清单匹配
  dataVersion.value += 1
}

async function startCheck() {
  if (!numberId) {
    return
  }
  checking.value = true
  progress.value = 0
  try {
    const { taskId } = await checkApi.start(numberId)
    pollTask(taskId)
  } catch {
    checking.value = false
  }
}

function pollTask(taskId: number) {
  timer = window.setInterval(async () => {
    try {
      const task = await taskApi.get(taskId)
      progress.value = task?.progress ?? 0
      if (task?.status === 'SUCCESS') {
        stopPoll()
        ElMessage.success(task.message || '核查完成')
        await refreshOverview()
        tab.value = 'issues'
      } else if (task?.status === 'FAILED') {
        stopPoll()
        ElMessage.error(task.message || '核查失败')
      }
    } catch {
      stopPoll()
    }
  }, 1500)
}

function stopPoll() {
  checking.value = false
  if (timer) {
    window.clearInterval(timer)
    timer = undefined
  }
}

async function generateReport() {
  if (!numberId) {
    return
  }
  const report = await reportApi.generate(numberId)
  ElMessage.success('报告初稿已生成')
  await refreshOverview()
  tab.value = 'report'
  return report
}

/** 工程量清单 → 图纸清单：切到图纸清单并定位到对应材料 */
const drawingFocus = ref<{ key: string; seq: number }>()
let drawingFocusSeq = 0

function onIssueFilter(filter: { level?: number; reviewStatus?: string }) {
  // 每次都换新对象：重复点同一张卡片也能重新带上条件取数
  issueFilter.value = { ...filter }
  tab.value = 'issues'
}

function onLocateDrawing(key: string) {
  // seq 自增，连续定位同一行时也要重新滚动/闪烁
  drawingFocus.value = { key, seq: ++drawingFocusSeq }
  tab.value = 'drawing-boq'
}

/** 重复计费 → 施工光缆：切到对应页签并展开该重复组 */
const dupFocus = ref<number>()

function onLocateDup(group: number) {
  dupFocus.value = undefined
  tab.value = 'construction-cable'
  nextTick(() => {
    dupFocus.value = group
  })
}

function onLocate(rowNo?: number) {
  // 先清空再设置：连续定位同一行时，值不变 watch 不会触发，滚动/闪烁就不会重来
  highlightRow.value = undefined
  tab.value = 'boq'
  nextTick(() => {
    highlightRow.value = rowNo
  })
}

const figureFocus = ref<IssueFigureRef>()
/** 每次定位自增，作为 DrawingJump 的 key：重复点同一条疑点也能重新打开并定位 */
const figureSeq = ref(0)

/**
 * 疑点图元 → 图纸清单同款多页候选：首选图元所在页排最前，其余同材料页来自 related。
 * 图框范围用于整页标红，图元框留给查看器做精确落点。
 */
const figureSources = computed<DrawingSource[]>(() => {
  const ref = figureFocus.value
  if (!ref) {
    return []
  }
  const seen = new Set<string>()
  const sources: DrawingSource[] = []
  for (const item of [ref, ...(ref.related ?? [])]) {
    if (!item?.fileId || (!item.bbox && !item.frameBBox)) {
      continue
    }
    const sourceKey = `${item.fileId}|${item.frame ?? 'x'}`
    if (seen.has(sourceKey)) {
      continue
    }
    seen.add(sourceKey)
    sources.push({
      fileId: item.fileId,
      fileName: item.fileName || '图纸',
      frame: item.frame ?? null,
      sheet: item.sheet ?? null,
      title: item.title ?? null,
      bbox: item.frameBBox ?? item.bbox ?? null,
      tableBox: null,
      tables: [],
    })
  }
  return sources
})

const figureAnchor = computed(() => (figureFocus.value
  ? { fileId: figureFocus.value.fileId, frame: figureFocus.value.frame ?? null }
  : null))

/** 疑点详情/列表 → 图纸预览：复用图纸清单的预览，按图元坐标精确定位并标红 */
function onLocateFigure(figure: IssueFigureRef) {
  figureFocus.value = figure
  figureSeq.value += 1
}

/** 归档（F1 流程终点）：报告确认后归档留痕 */
async function archive() {
  if (!numberId) {
    return
  }
  await projectApi.transit(numberId, 'ARCHIVED')
  ElMessage.success('项目已归档')
  await refreshOverview()
}

onMounted(async () => {
  await loadAll()
  const queryTab = route.query.tab as string | undefined
  if (queryTab) {
    tab.value = queryTab
  }
  // 外部链接带行号进来（如疑点导出/跳转），和疑点列表点击走同一套定位逻辑
  const row = route.query.row as string | undefined
  if (row) {
    onLocate(Number(row))
  }
})

onBeforeUnmount(stopPoll)
</script>

<style scoped>
/* 长项目名 + 多个操作按钮时不挤掉标题：按钮可整组换行，标题自身也允许折行 */
:deep(.el-page-header__header) {
  flex-wrap: wrap;
  row-gap: 8px;
}
:deep(.el-page-header__left) {
  flex: 1 1 480px;
  min-width: 0;
  margin-right: 16px;
}
:deep(.el-page-header__content) {
  min-width: 0;
  line-height: 1.5;
  white-space: normal;
  word-break: break-all;
}
.actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}
.meta {
  margin: 16px 0;
}
/* 合同/订单编号、单位名称较长时按字符折行，不再被截断 */
.meta :deep(.el-descriptions__cell) {
  word-break: break-all;
}
.meta :deep(.el-descriptions__label) {
  min-width: 104px;
}
.tabs {
  background: #fff;
  padding: 0 16px 16px;
  border-radius: 4px;
}
</style>
