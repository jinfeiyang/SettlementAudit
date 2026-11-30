<template>
  <div>
    <el-dialog v-model="createVisible" title="新增反馈" width="960px" destroy-on-close>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="88px">
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="问题类型" prop="feedbackType">
              <el-select v-model="form.feedbackType" placeholder="请选择" style="width: 260px">
                <el-option v-for="(label, value) in typeOptions" :key="value" :label="label" :value="value" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="标题" prop="title">
              <el-input v-model="form.title" maxlength="60" show-word-limit placeholder="一句话描述问题" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="联系方式">
              <el-input v-model="form.contact" maxlength="50" placeholder="手机/工号/钉钉（选填）" />
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="问题描述" prop="content">
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="4"
            maxlength="1000"
            show-word-limit
            placeholder="请描述操作步骤、期望结果和实际结果；涉及具体项目时请写项目名称"
          />
        </el-form-item>

        <el-form-item label="截图">
          <div class="uploader">
            <el-upload
              action="#"
              :show-file-list="false"
              :http-request="onUpload"
              :disabled="uploading"
              accept="image/png,image/jpeg,image/gif,image/webp,image/bmp"
              multiple
            >
              <div class="upload-box" :class="{ disabled: uploading }">
                <el-icon><Plus /></el-icon>
                <span>{{ uploading ? '上传中' : '上传截图' }}</span>
              </div>
            </el-upload>
            <div v-for="(img, i) in attachments" :key="img.path" class="thumb">
              <el-image
                :src="img.url"
                fit="cover"
                :preview-src-list="previewList"
                :initial-index="i"
                preview-teleported
              />
              <el-icon class="remove" @click="removeImage(i)"><Close /></el-icon>
            </div>
          </div>
          <div class="hint">支持 png/jpg/gif/webp，单张不超过 5MB，最多 5 张</div>
        </el-form-item>

      </el-form>

      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="onSubmit">提交反馈</el-button>
      </template>
    </el-dialog>

    <el-card shadow="never" class="list-card">
      <template #header>
        <div class="card-header header-right">
          <div class="tools">
            <el-button type="primary" @click="openCreate">新增反馈</el-button>
            <el-switch v-if="store.isManager" v-model="showAll" active-text="查看全部" @change="onScopeChange" />
            <el-select
              v-model="query.status"
              placeholder="全部状态"
              clearable
              style="width: 120px"
              @change="reload"
            >
              <el-option label="待处理" value="PENDING" />
              <el-option label="处理中" value="PROCESSING" />
              <el-option label="已解决" value="DONE" />
            </el-select>
          </div>
        </div>
      </template>

      <el-table v-loading="loading" :data="rows" empty-text="暂无反馈记录">
        <el-table-column label="提交时间" width="160">
          <template #default="{ row }">{{ datetime(row.createTime) }}</template>
        </el-table-column>
        <el-table-column prop="feedbackTypeName" label="类型" width="100" />
        <el-table-column prop="title" label="标题" min-width="260" class-name="wrap-cell" />
        <el-table-column v-if="showAll" label="提交人" width="140">
          <template #default="{ row }">{{ row.realName || row.username || '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.status)" size="small" effect="plain">{{ row.statusName }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理人" width="120">
          <template #default="{ row }">{{ row.replyBy || '-' }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row, 'view')">查看</el-button>
            <el-button v-if="store.isManager" link type="primary" @click="openDetail(row, 'reply')">处理</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-pagination
        class="pager"
        :current-page="query.page"
        :page-size="query.size"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next, jumper"
        @current-change="onPageChange"
        @size-change="onSizeChange"
      />
    </el-card>

    <el-dialog v-model="detailVisible" :title="detailMode === 'reply' ? '处理反馈' : '反馈详情'" width="680px">
      <template v-if="detail">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="类型">{{ detail.feedbackTypeName }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag :type="statusTag(detail.status)" size="small" effect="plain">{{ detail.statusName }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="提交人">
            {{ detail.realName || detail.username || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="提交时间">{{ datetime(detail.createTime) }}</el-descriptions-item>
          <el-descriptions-item label="联系方式">{{ detail.contact || '-' }}</el-descriptions-item>
          <el-descriptions-item label="所在页面">{{ detail.pageUrl || '-' }}</el-descriptions-item>
          <el-descriptions-item label="标题" :span="2">{{ detail.title }}</el-descriptions-item>
          <el-descriptions-item label="问题描述" :span="2">
            <div class="content-text">{{ detail.content }}</div>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="detail.attachments.length" class="detail-images">
          <el-image
            v-for="(url, i) in detailImages"
            :key="i"
            :src="url"
            fit="cover"
            :preview-src-list="detailImages"
            :initial-index="i"
            preview-teleported
          />
        </div>

        <el-alert
          v-if="detail.reply"
          class="reply-hint"
          type="success"
          :closable="false"
          :title="`${detail.replyBy || '管理员'} 于 ${datetime(detail.replyTime)} 回复`"
          :description="detail.reply"
        />

        <el-form v-if="store.isManager && detailMode === 'reply'" :model="replyForm" label-width="76px" class="reply-form">
          <el-form-item label="处理结果">
            <el-select v-model="replyForm.status" style="width: 160px">
              <el-option label="待处理" value="PENDING" />
              <el-option label="处理中" value="PROCESSING" />
              <el-option label="已解决" value="DONE" />
            </el-select>
          </el-form-item>
          <el-form-item label="回复">
            <el-input
              v-model="replyForm.reply"
              type="textarea"
              :rows="3"
              maxlength="500"
              show-word-limit
              placeholder="说明处理结论或后续计划"
            />
          </el-form-item>
        </el-form>
      </template>

      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
        <el-button
          v-if="store.isManager && detailMode === 'reply'"
          type="primary"
          :loading="replying"
          @click="submitReply"
        >保存处理结果</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { Close, Plus } from '@element-plus/icons-vue'
import { feedbackApi, type FeedbackVO } from '@/api'
import { useAppStore } from '@/stores/app'
import { datetime } from '@/utils/format'

const route = useRoute()
const store = useAppStore()

const typeOptions: Record<string, string> = {
  BUG: '功能异常',
  DATA: '数据错误',
  SUGGESTION: '体验建议',
  OTHER: '其他',
}

const createVisible = ref(false)
const formRef = ref<FormInstance>()
const form = reactive({
  feedbackType: 'BUG',
  title: '',
  content: '',
  contact: '',
})
const rules: FormRules = {
  feedbackType: [{ required: true, message: '请选择问题类型', trigger: 'change' }],
  title: [{ required: true, message: '请填写问题标题', trigger: 'blur' }],
  content: [{ required: true, message: '请描述具体问题', trigger: 'blur' }],
}

const attachments = ref<{ path: string; url: string }[]>([])
const previewList = computed(() => attachments.value.map((a) => a.url))
const uploading = ref(false)
const submitting = ref(false)

const rows = ref<FeedbackVO[]>([])
const total = ref(0)
const loading = ref(false)
const showAll = ref(false)
const query = reactive({ status: '', page: 1, size: 10 })

const detailVisible = ref(false)
const detailMode = ref<'view' | 'reply'>('view')
const detail = ref<FeedbackVO>()
const detailImages = ref<string[]>([])
const replying = ref(false)
const replyForm = reactive({ status: 'PENDING', reply: '' })

function statusTag(status: string): 'warning' | 'primary' | 'success' {
  if (status === 'PROCESSING') {
    return 'primary'
  }
  return status === 'DONE' ? 'success' : 'warning'
}

async function onUpload(options: any) {
  if (attachments.value.length >= 5) {
    ElMessage.warning('最多上传 5 张截图')
    return
  }
  uploading.value = true
  try {
    const res = await feedbackApi.upload(options.file)
    attachments.value.push({ path: res.path, url: URL.createObjectURL(options.file) })
    options.onSuccess?.(res)
  } catch (e) {
    options.onError?.(e)
  } finally {
    uploading.value = false
  }
}

function removeImage(index: number) {
  const [removed] = attachments.value.splice(index, 1)
  if (removed) {
    URL.revokeObjectURL(removed.url)
  }
}

function resetForm() {
  form.title = ''
  form.content = ''
  form.contact = ''
  form.feedbackType = 'BUG'
  attachments.value.forEach((a) => URL.revokeObjectURL(a.url))
  attachments.value = []
  formRef.value?.clearValidate()
}

function openCreate() {
  resetForm()
  createVisible.value = true
}

async function onSubmit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    return
  }
  submitting.value = true
  try {
    await feedbackApi.submit({
      ...form,
      pageUrl: route.path,
      attachments: attachments.value.map((a) => a.path),
    })
    ElMessage.success('反馈已提交，感谢你的反馈')
    createVisible.value = false
    resetForm()
    query.page = 1
    await reload()
  } finally {
    submitting.value = false
  }
}

async function reload() {
  loading.value = true
  try {
    const res = await feedbackApi.page({
      status: query.status || undefined,
      all: showAll.value,
      page: query.page,
      size: query.size,
    })
    rows.value = res.records
    total.value = res.total
  } finally {
    loading.value = false
  }
}

function onScopeChange() {
  query.page = 1
  reload()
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

async function openDetail(row: FeedbackVO, mode: 'view' | 'reply' = 'view') {
  detail.value = row
  detailMode.value = store.isManager ? mode : 'view'
  replyForm.status = row.status === 'PENDING' ? 'PROCESSING' : row.status
  replyForm.reply = row.reply ?? ''
  detailVisible.value = true
  detailImages.value = []
  for (const path of row.attachments || []) {
    try {
      const blob = await feedbackApi.attachment(path)
      detailImages.value.push(URL.createObjectURL(blob))
    } catch {
      // 单张图片读取失败不影响其他内容展示
    }
  }
}

async function submitReply() {
  if (!detail.value) {
    return
  }
  replying.value = true
  try {
    await feedbackApi.reply(detail.value.id, { ...replyForm })
    ElMessage.success('处理结果已保存')
    detailVisible.value = false
    await reload()
  } finally {
    replying.value = false
  }
}

onMounted(reload)

onBeforeUnmount(() => {
  attachments.value.forEach((a) => URL.revokeObjectURL(a.url))
  detailImages.value.forEach((u) => URL.revokeObjectURL(u))
})
</script>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.header-right {
  justify-content: flex-start;
}
.tools {
  display: flex;
  align-items: center;
  gap: 16px;
}
.uploader {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}
.upload-box {
  width: 88px;
  height: 88px;
  border: 1px dashed #cdd0d6;
  border-radius: 6px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  color: #909399;
  font-size: 12px;
  cursor: pointer;
}
.upload-box:hover {
  border-color: #409eff;
  color: #409eff;
}
.upload-box.disabled {
  cursor: not-allowed;
  opacity: 0.6;
}
.thumb {
  position: relative;
  width: 88px;
  height: 88px;
  border-radius: 6px;
  overflow: hidden;
}
.thumb :deep(.el-image) {
  width: 100%;
  height: 100%;
}
.thumb .remove {
  position: absolute;
  top: 2px;
  right: 2px;
  background: rgba(0, 0, 0, 0.55);
  color: #fff;
  border-radius: 50%;
  padding: 2px;
  cursor: pointer;
}
.hint {
  color: #a8abb2;
  font-size: 12px;
  margin-top: 4px;
  flex-basis: 100%;
  width: 100%;
}
.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
.content-text {
  white-space: pre-wrap;
  word-break: break-word;
}
.detail-images {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
.detail-images :deep(.el-image) {
  width: 96px;
  height: 96px;
  border-radius: 6px;
  border: 1px solid #ebeef5;
}
.reply-hint {
  margin-top: 12px;
}
.reply-form {
  margin-top: 16px;
}
</style>
