<script setup lang="ts">
import { ref, watch } from "vue";
import { academic, integer, json } from "./adminApi";
import type { AdminRequest, Id, Page } from "./adminApi";

interface Notice { id: Id; title: string }
interface Statistics {
  courseCode: string;
  courseName: string;
  sections: Id;
  plannedCapacity: Id;
  importedEnrolled: Id | null;
  requestedTextbooks: Id;
}
interface Capacity { capacity: number; occupied: number; available: number; activeEnrollments: number; heldSeats: number }

const props = defineProps<{
  mode: "notices" | "statistics";
  request: AdminRequest;
  downloadCsv: (url: string) => Promise<Blob>;
}>();
const term = ref("");
const title = ref("");
const body = ref("");
const report = ref<Page<Statistics>>();
const loadedTerm = ref("");
const classId = ref("");
const capacity = ref<Capacity>();
const busy = ref(false);
const error = ref("");
const status = ref("");
let requestId: string | undefined;

watch([term, title, body], () => { requestId = undefined; });

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  status.value = "";
  error.value = "";
  try { await action(); }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "操作失败，请重试。"; }
  finally { busy.value = false; }
}

function publish() {
  return run(async () => {
    requestId ??= crypto.randomUUID();
    const notice = await props.request<Notice>(academic + "/notices",
      json("POST", { termCode: term.value, requestId, title: title.value, body: body.value }));
    status.value = "已发布公告：" + notice.title;
    title.value = "";
    body.value = "";
  });
}

function load(page = 1, code = term.value) {
  return run(async () => {
    report.value = undefined;
    const query = new URLSearchParams({ termCode: code, page: String(page) });
    report.value = await props.request<Page<Statistics>>(academic + "/statistics?" + query);
    loadedTerm.value = code;
  });
}

function exportCsv() {
  return run(async () => {
    const query = new URLSearchParams({ termCode: loadedTerm.value });
    const blob = await props.downloadCsv(academic + "/statistics/export?" + query);
    const objectUrl = URL.createObjectURL(blob);
    const link = document.createElement("a");
    link.href = objectUrl;
    link.download = loadedTerm.value + "-academic-statistics.csv";
    link.click();
    setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
  });
}

function loadCapacity() {
  return run(async () => {
    capacity.value = undefined;
    const id = integer(classId.value);
    capacity.value = await props.request<Capacity>("/api/v1/admin/enrollment/classes/" + id + "/capacity");
  });
}
</script>

<template>
  <section v-if="mode === 'notices'" class="admin-workflow" aria-label="发布公告">
    <h3>发布教务公告</h3>
    <form class="admin-fields notices" @submit.prevent="publish">
      <label>公告学期代码<input v-model.trim="term" maxlength="40" required :disabled="busy"></label>
      <label>公告标题<input v-model.trim="title" maxlength="120" required :disabled="busy"></label>
      <label>公告内容<textarea v-model.trim="body" maxlength="2000" rows="6" required :disabled="busy"></textarea></label>
      <button :disabled="busy">发布公告</button>
    </form>
    <p v-if="busy" role="status">正在发布…</p>
    <p v-if="status" role="status">{{ status }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
  <section v-else class="admin-workflow" aria-label="教务统计">
    <h3>学期课程统计</h3>
    <form class="admin-fields" @submit.prevent="load()">
      <label>统计学期代码<input v-model.trim="term" maxlength="40" required :disabled="busy"></label>
      <button :disabled="busy">查询统计</button>
    </form>
    <template v-if="report">
      <p v-if="!report.items.length">该页暂无教学班统计。</p>
      <template v-else>
        <div class="report-table" tabindex="0" role="region" aria-label="学期课程统计表">
          <table>
            <caption>{{ loadedTerm }} 课程汇总</caption>
            <thead><tr><th scope="col">课程</th><th scope="col">教学班数</th><th scope="col">计划容量</th>
              <th scope="col">导入选课人数</th><th scope="col">教材需求登记数</th></tr></thead>
            <tbody>
              <tr v-for="row in report.items" :key="row.courseCode">
                <th scope="row">{{ row.courseCode }} · {{ row.courseName }}</th>
                <td>{{ row.sections }}</td><td>{{ row.plannedCapacity }}</td>
                <td>{{ row.importedEnrolled ?? "未完整导入" }}</td><td>{{ row.requestedTextbooks }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p>教材需求为已登记数量，包含历史登记。实时余量可按教学班查询。</p>
        <button type="button" :disabled="busy" @click="exportCsv">导出 CSV</button>
      </template>
      <nav class="academic-actions" aria-label="统计分页">
        <button :disabled="busy || report.page <= 1" @click="load(report.page - 1, loadedTerm)">上一页</button>
        <button :disabled="busy || report.page * report.size >= report.total" @click="load(report.page + 1, loadedTerm)">下一页</button>
      </nav>
    </template>
    <h4>教学班实时容量</h4>
    <form class="admin-fields" @submit.prevent="loadCapacity">
      <label>教学班 ID<input v-model.trim="classId" inputmode="numeric" required :disabled="busy"></label>
      <button :disabled="busy">查询容量</button>
    </form>
    <p v-if="capacity">容量 {{ capacity.capacity }} · 已占用 {{ capacity.occupied }} · 余量 {{ capacity.available }} ·
      已确认 {{ capacity.activeEnrollments }} · 待释放 {{ capacity.heldSeats }}</p>
    <p v-if="busy" role="status">正在处理…</p>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.notices { display: grid; }
.report-table { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; }
caption, th, td { padding: .5rem; text-align: left; }
th, td { border-bottom: 1px solid #e3e8ec; }
</style>
