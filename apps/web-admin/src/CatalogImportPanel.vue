<script setup lang="ts">
import { ref, watch, computed } from "vue";
import { academic, formatJson, integer } from "./adminApi";
import type { AdminRequest, Id, Page } from "./adminApi";
const props = defineProps<{ request: AdminRequest }>();
const base = academic + "/catalog/batches";
interface Batch { batchId: Id; termCode: string; sourceId: string; courseCount: number; createdAt: string; rollbackSupported: boolean }
interface Course { courseCode: string; courseName: string; credits: number; department: string }
interface Detail { batchId: Id; termCode: string; source: Record<string, string>; courses: Page<Course> }
interface Review { field: string; reason: string; sourceLocation: { page?: number; table?: number; row?: number } | null }
interface Preview { added: Course[]; modified: { before: Course; after: Course }[]; missing: Course[]; unchanged: number; reviewItems: Review[] }
interface Result { batchId: Id; courseCount: number; reused: boolean }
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
  });
}
function read(id: Id, number = 1) {
  return run(async () => {
    detail.value = await props.request<Detail>(`${base}/${id}?page=${number}&size=20`);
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
</script>

<template>
  <section class="admin-workflow" aria-label="导入控制台">
    <h3>开课目录导入</h3>
    <p>提交离线导入工具生成的 JSON。目录批次是历史快照，当前不支持回滚。更正时重新预览并导入新批次。</p>
    <form class="admin-fields" @submit.prevent="list()">
      <label>学期代码<input v-model.trim="term" required :disabled="busy"></label>
      <button :disabled="busy">查询批次</button>
    </form>
    <template v-if="page">
      <p v-if="!page.items.length">该学期暂无导入批次。</p>
      <ul><li v-for="row in page.items" :key="String(row.batchId)">
        <button :disabled="busy" @click="read(row.batchId)">批次 {{ row.batchId }}</button>
        {{ row.createdAt }} · {{ row.sourceId }} · {{ row.courseCount }} 门
      </li></ul>
      <div class="academic-actions">
        <button :disabled="busy || page.page <= 1" @click="list(page.page - 1, batchTerm)">上一批次页</button>
        <button :disabled="busy || page.page * page.size >= page.total" @click="list(page.page + 1, batchTerm)">下一批次页</button>
      </div>
    </template>
    <template v-if="detail">
      <h4>批次 {{ detail.batchId }} · {{ detail.termCode }}</h4>
      <button type="button" disabled aria-describedby="catalog-rollback-help">回滚批次</button>
      <p id="catalog-rollback-help">此批次不支持回滚。请更正数据、重新预览并导入新的批次。</p>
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
    <p v-if="result" role="status">{{ result.reused ? "已复用批次" : "已保存批次" }} {{ result.batchId }} · {{ result.courseCount }} 门
      <button :disabled="busy" @click="read(result.batchId)">查看结果</button>
    </p>
    <p v-if="busy" role="status">处理中…</p><p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>
