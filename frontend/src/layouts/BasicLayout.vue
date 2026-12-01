<template>
  <el-container class="layout">
    <el-aside width="220px" class="aside">
      <div class="logo">造价结算 AI 预审</div>
      <el-menu
        router
        :default-active="activeMenu"
        background-color="#001529"
        text-color="#cfd8e3"
        active-text-color="#409eff"
      >
        <el-menu-item v-for="item in menus" :key="item.path" :index="'/' + item.path">
          <el-icon>
            <component :is="item.iconComponent" />
          </el-icon>
          <span>{{ item.title }}</span>
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span class="title">通信工程造价结算 AI 预审分析工具</span>
        <div class="right">
          <el-tooltip :content="aiTooltip" placement="bottom">
            <div class="ai-switch">
              <span>AI 归因</span>
              <el-switch v-model="aiAttribution" size="small" :loading="aiSwitchLoading" @change="onAttributionChange" />
              <span class="ai-dot" :class="`ai-dot--${aiStatusLevel}`" />
            </div>
          </el-tooltip>
          <el-tag v-if="store.user" size="small" effect="plain">{{ store.user.roleName }}</el-tag>
          <el-dropdown @command="onCommand">
            <span class="user">
              {{ store.displayName }}
              <el-icon><ArrowDown /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="logout">退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </el-header>
      <el-main>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { useMenus } from '@/composables/useMenus'
import { useAppStore } from '@/stores/app'
import { settingsApi, type AiSettings } from '@/api'
import {
  ArrowDown,
  ChatDotSquare,
  Collection,
  Document,
  Folder,
  Odometer,
  User,
  Warning,
  Menu as IconMenu,
} from '@element-plus/icons-vue'

const iconMap: Record<string, any> = {
  Odometer,
  Folder,
  Warning,
  Document,
  Collection,
  User,
  ChatDotSquare,
  Menu: IconMenu,
}

const route = useRoute()
const router = useRouter()
const store = useAppStore()

const menus = computed(() =>
  useMenus().filter((m) => !m.managerOnly || store.isManager).map((m) => ({
    path: m.path.replace(/^\//, ''),
    title: m.title,
    icon: m.icon,
    iconComponent: iconMap[m.icon] ?? IconMenu,
  })),
)

const activeMenu = computed(() => {
  if (route.path.startsWith('/projects')) {
    return '/projects'
  }
  return route.path
})

function onCommand(command: string) {
  if (command === 'logout') {
    store.logout()
    router.push('/login')
  }
}

const aiAttribution = ref(false)
const aiSwitchLoading = ref(false)
// 报告 AI 开关已移到报告页，这里仅保留其值以免切换归因开关时覆盖对方状态
const reportAiEnabled = ref(false)
// AI 服务健康状态：让开关旁边的圆点能区分「服务正常 / 可达但大模型未配置 / 不可达」
const aiStatus = ref('')
const aiStatusMessage = ref('')

const aiStatusLevel = computed(() => {
  if (!aiAttribution.value) return 'off'
  // 后端未返回状态（旧版本后端或接口异常）时显示灰色未知，不能误判成不可达
  if (!aiStatus.value) return 'unknown'
  if (aiStatus.value === 'OK') return 'ok'
  if (aiStatus.value === 'LLM_NOT_CONFIGURED') return 'warn'
  return 'error'
})

const aiTooltip = computed(() => {
  const base = '开启后，核查时用 AI 为疑点生成归因说明（不影响判定与金额）'
  if (!aiAttribution.value) return base
  if (!aiStatus.value) return `${base}｜未获取到 AI 服务状态`
  return `AI 归因已开启｜${aiStatusMessage.value || aiStatus.value}`
})

function applySettings(settings: AiSettings) {
  aiAttribution.value = settings.llmAttributionEnabled
  reportAiEnabled.value = settings.reportAiEnabled
  aiStatus.value = settings.aiStatus || ''
  aiStatusMessage.value = settings.aiStatusMessage || ''
}

onMounted(async () => {
  try {
    applySettings(await settingsApi.get())
  } catch {
    // 设置读取失败时保持默认关闭，不阻断页面
  }
})

async function onAttributionChange() {
  aiSwitchLoading.value = true
  try {
    const settings = await settingsApi.update({
      llmAttributionEnabled: aiAttribution.value,
      reportAiEnabled: reportAiEnabled.value,
    })
    applySettings(settings)
    if (!aiAttribution.value) {
      ElMessage.success('已关闭 AI 归因')
    } else if (aiStatus.value === 'OK') {
      ElMessage.success('已开启 AI 归因')
    } else if (!aiStatus.value) {
      ElMessage.info('已开启 AI 归因，但未获取到 AI 服务状态，请确认后端已更新并重启')
    } else {
      ElMessage.warning(`已开启 AI 归因，但${aiStatusMessage.value || 'AI 服务状态异常'}，重新核查前请先处理`)
    }
  } catch {
    aiAttribution.value = !aiAttribution.value
    ElMessage.error('AI 设置失败')
  } finally {
    aiSwitchLoading.value = false
  }
}
</script>

<style scoped>
.layout {
  height: 100%;
}
.aside {
  background-color: #001529;
}
.logo {
  height: 56px;
  line-height: 56px;
  color: #fff;
  text-align: center;
  font-weight: 600;
  letter-spacing: 1px;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid #e4e7ed;
}
.title {
  font-size: 16px;
  font-weight: 600;
}
.right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.user {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 14px;
  color: #303133;
  cursor: pointer;
}
.ai-switch {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: #606266;
  cursor: default;
}
.ai-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: #c0c4cc;
}
.ai-dot--ok {
  background-color: #67c23a;
}
.ai-dot--warn {
  background-color: #e6a23c;
}
.ai-dot--unknown {
  background-color: #909399;
}
.ai-dot--error {
  background-color: #f56c6c;
}
</style>
