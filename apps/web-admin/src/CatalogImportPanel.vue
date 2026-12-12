<script setup lang="ts">
import { ref, watch, computed } from "vue";
import { academic, formatJson, integer } from "./adminApi";
import type { AdminRequest, Id, Page } from "./adminApi";
const props = defineProps<{ request: AdminRequest }>();
const base = academic + "/catalog/batches";
interface BatchStatus { rollbackSupported: boolean; rolledBackAt: string | null; current: boolean }
interface Batch extends BatchStatus { batchId: Id; termCode: string; sourceId: string; courseCount: number; createdAt: string }
interface Course { courseCode: string; courseName: string; credits: number; department: string }
interface Detail extends BatchStatus { batchId: Id; termCode: string; source: Record<string, string>; courses: Page<Course> }
interface Review { field: string; reason: string; sourceLocation: { page?: number; table?: number; row?: number } | null }
interface Preview { added: Course[]; modified: { before: Course; after: Course }[]; missing: Course[]; unchanged: number; reviewItems: Review[] }
interface Result { batchId: Id; courseCount: number; reused: boolean; rolledBackAt: string | null }
interface RollbackResult { batchId: Id; rolledBackAt: string; currentBatchId: Id | null; alreadyRolledBack: boolean }
const term = ref("");
const batchTerm = ref("");
const sourceJson = ref("");
const baseline = ref("");
const busy = ref(false);
const error = ref("");
const page = ref<Page<Batch>>();
const detail = ref<Detail>();
const preview = ref<Preview>();
const result = ref<Result>();
const rollbackResult = ref<RollbackResult>();
const confirmingRollback = ref(false);
const confirmed = ref(false);
const canSave = computed(() => preview.value && !preview.value.reviewItems.length && confirmed.value);
watch([sourceJson, baseline], () => {
  preview.value = undefined;
  result.value = undefined;
  confirmed.value = false;
}, { flush: "sync" });

async function run(task: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try { await task(); }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "导入操作失败。"; }
  finally { busy.value = false; }
}
function list(number = 1, code = term.value) {
  return run(async () => {
    const query = new URLSearchParams({ termCode: code, page: String(number), size: "20" });
    page.value = await props.request<Page<Batch>>(base + "?" + query);
    batchTerm.value = code;
    if (detail.value && detail.value.termCode !== code.toUpperCase()) {
      detail.value = undefined;
      confirmingRollback.value = false;
    }
  });
}
function read(id: Id, number = 1) {
  return run(async () => {
    detail.value = await props.request<Detail>(`${base}/${id}?page=${number}&size=20`);
    confirmingRollback.value = false;
  });
}
function loadFile(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (file) void run(async () => {
    if (file.size > 20 * 1024 * 1024) throw new Error("文件超过 20 MiB，请拆分批次。");
    sourceJson.value = await file.text();
  });
}
function prepare() {
  return run(async () => {
    preview.value = undefined;
    confirmed.value = false;
    result.value = undefined;
    const suffix = baseline.value ? "?baseBatchId=" + integer(baseline.value) : "";
    preview.value = await props.request<Preview>(base + "/preview" + suffix, { method: "POST", body: sourceJson.value });
  });
}
function save() {
  return run(async () => {
    if (!canSave.value) return;
    result.value = await props.request<Result>(base, { method: "POST", body: sourceJson.value });
    confirmed.value = false;
  });
}
function rollback() {
  const target = detail.value;
  if (!target?.rollbackSupported || !confirmingRollback.value) return;
  return run(async () => {
    rollbackResult.value = undefined;
    const changed = await props.request<RollbackResult>(`${base}/${target.batchId}/rollback`, { method: "POST" });
    detail.value = { ...target, rollbackSupported: false, rolledBackAt: changed.rolledBackAt, current: false };
    confirmingRollback.value = false;
    rollbackResult.value = changed;
    if (result.value?.batchId === changed.batchId) {
      result.value = { ...result.value, rolledBackAt: changed.rolledBackAt };
    }
    for (const batch of page.value?.items ?? []) {
      if (batch.termCode !== target.termCode) continue;
      batch.current = batch.batchId === changed.currentBatchId;
      if (batch.batchId === changed.batchId) {
        batch.rolledBackAt = changed.rolledBackAt;
        batch.rollbackSupported = false;
      }
    }
  });
}
function batchStatus(batch: BatchStatus) {
  if (batch.rolledBackAt) return "已回滚";
  return batch.current ? "当前批次" : "历史批次";
}
function viewCurrentBatch() {
  const id = rollbackResult.value?.currentBatchId;
  if (id != null) return read(id);
}
</script>

<template>
  <section class="admin-workflow" aria-label="导入控制台">
    <h3>开课目录导入</h3>
    <p>提交离线导入工具生成的 JSON。学期目录采用最近一次有效导入，来源和历史批次可随时查询。</p>
    <form class="admin-fields" @submit.prevent="list()">
      <label>学期代码<input v-model.trim="term" required :disabled="busy"></label>
      <button :disabled="busy">查询批次</button>
    </form>
    <template v-if="page">
      <p v-if="!page.items.length">该学期暂无导入批次。</p>
      <ul><li v-for="row in page.items" :key="String(row.batchId)">
        <button :disabled="busy" @click="read(row.batchId)">批次 {{ row.batchId }}</button>
        {{ row.createdAt }} · {{ row.sourceId }} · {{ row.courseCount }} 门 · {{ batchStatus(row) }}
      </li></ul>
      <div class="academic-actions">
        <button :disabled="busy || page.page <= 1" @click="list(page.page - 1, batchTerm)">上一批次页</button>
        <button :disabled="busy || page.page * page.size >= page.total" @click="list(page.page + 1, batchTerm)">下一批次页</button>
      </div>
    </template>
    <template v-if="detail">
      <h4>批次 {{ detail.batchId }} · {{ detail.termCode }} · {{ batchStatus(detail) }}</h4>
      <p v-if="detail.rolledBackAt">回滚时间 {{ detail.rolledBackAt }}</p>
      <div class="academic-actions">
        <button type="button" :disabled="busy" @click="baseline = String(detail.batchId)">作为对比基线</button>
        <button v-if="detail.rollbackSupported && !confirmingRollback" type="button" :disabled="busy" @click="confirmingRollback = true">回滚批次</button>
      </div>
      <div v-if="confirmingRollback" role="group" aria-label="确认回滚批次">
        <p>回滚将撤销该批次在学期目录中的有效状态，并保留来源和导入明细。</p>
        <div class="academic-actions">
          <button type="button" :disabled="busy" @click="rollback">确认回滚</button>
          <button type="button" :disabled="busy" @click="confirmingRollback = false">取消</button>
        </div>
      </div>
      <details><summary>来源与版本</summary>
        <dl><template v-for="(value, key) in detail.source" :key="key"><dt>{{ key }}</dt><dd>{{ value }}</dd></template></dl>
      </details>
      <p v-if="!detail.courses.items.length">本页无课程。</p>
      <ul><li v-for="course in detail.courses.items" :key="course.courseCode">
        {{ course.courseCode }} · {{ course.courseName }} · {{ course.department }} · {{ course.credits }} 学分
      </li></ul>
      <div class="academic-actions">
        <button :disabled="busy || detail.courses.page <= 1" @click="read(detail.batchId, detail.courses.page - 1)">上一课程页</button>
        <button :disabled="busy || detail.courses.page * detail.courses.size >= detail.courses.total" @click="read(detail.batchId, detail.courses.page + 1)">下一课程页</button>
      </div>
    </template>
    <form class="admin-fields" @submit.prevent="prepare">
      <label>目录文件<input type="file" accept=".json,application/json" :disabled="busy" @change="loadFile"></label>
      <label>目录 JSON<textarea v-model="sourceJson" rows="7" required :disabled="busy"></textarea></label>
      <label>基线批次编号（选填）<input v-model.trim="baseline" inputmode="numeric" :disabled="busy"></label>
      <button :disabled="busy">预览差异</button>
    </form>
    <template v-if="preview">
      <p>新增 {{ preview.added.length }} · 修改 {{ preview.modified.length }} · 基线有而本批缺失 {{ preview.missing.length }} · 未变 {{ preview.unchanged }}</p>
      <ul v-if="preview.reviewItems.length" aria-label="错误清单">
        <li v-for="(item, index) in preview.reviewItems" :key="index">
          {{ item.field }} · {{ item.reason }}
          <span v-if="item.sourceLocation">（页 {{ item.sourceLocation.page ?? "—" }}，表 {{ item.sourceLocation.table ?? "—" }}，行 {{ item.sourceLocation.row ?? "—" }}）</span>
        </li>
      </ul>
      <details><summary>新增</summary><pre>{{ formatJson(preview.added) }}</pre></details>
      <details><summary>修改前后</summary><pre>{{ formatJson(preview.modified) }}</pre></details>
      <details><summary>缺失</summary><pre>{{ formatJson(preview.missing) }}</pre></details>
      <label><input v-model="confirmed" type="checkbox" :disabled="busy || !!preview.reviewItems.length">已核对差异</label>
      <button :disabled="busy || !canSave" @click="save">保存批次</button>
    </template>
    <p v-if="rollbackResult" role="status">
      批次 {{ rollbackResult.batchId }} 已回滚。
      <template v-if="rollbackResult.currentBatchId !== null">当前批次 {{ rollbackResult.currentBatchId }}。
        <button :disabled="busy" @click="viewCurrentBatch">查看当前批次</button>
      </template>
      <template v-else>该学期暂无有效批次。</template>
    </p>
    <p v-if="result" role="status">{{ result.rolledBackAt ? "匹配已回滚批次" : result.reused ? "已复用批次" : "已保存批次" }} {{ result.batchId }} · {{ result.courseCount }} 门
      <button :disabled="busy" @click="read(result.batchId)">查看结果</button>
    </p>
    <p v-if="busy" role="status">处理中…</p><p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>
