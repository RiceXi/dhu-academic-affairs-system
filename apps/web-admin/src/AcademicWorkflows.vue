<script setup lang="ts">
import { ref, watch } from "vue";
import PublishedWeek from "./PublishedWeek.vue";
import { academic, AdminError, formatJson, integer, json, readJson, splitCodes } from "./adminApi";
import type { AdminRequest, Id, Page } from "./adminApi";
const props = defineProps<{ request: AdminRequest; mode: "curriculum" | "teaching" | "schedule" }>();
interface Plan { id: Id; planVersion: string; status: string }
interface Task { id: Id; courseCode: string; courseName: string; status: string }
interface Section { capacity: number; teacherCodes: string[]; majorCodes: string[]; meetings: unknown[]; majorPriority?: string }
interface TeachingClass { id: Id; version: number; section: Section }
interface TaskDetail { task: Task; classes: TeachingClass[] }
interface Draft { revision: Id; publishedRevision: Id | null; plan: unknown }
interface Conflict { code: string; teachingClassId: Id | null; otherClassId: Id | null; date: string | null; period: number | null; resourceCode: string | null }
interface Check { conflicts: Conflict[] }
const plansPath = academic + "/curriculum/plans";
const tasksPath = academic + "/teaching/tasks";
const schedulePath = "/api/v1/admin/schedule";
const busy = ref(false);
const error = ref("");
const success = ref("");
const term = ref("");
const termLoaded = ref("");
const course = ref("");
const major = ref("");
const year = ref(0);
const plans = ref<Plan[]>();
const draftJson = ref("");
const preview = ref<unknown>();
const draftDetail = ref<unknown>();
const prereqCodes = ref("");
const prereqCourse = ref("");
const prerequisiteVersion = ref<Id>();
const tasks = ref<Page<Task>>();
const taskDetail = ref<TaskDetail>();
const selectedClass = ref<TeachingClass>();
const capacity = ref(0);
const teachers = ref("");
const majors = ref("");
const priority = ref("");
const meetings = ref("");
const schedule = ref<Draft>();
const scheduleJson = ref("");
const check = ref<Check>();

watch(draftJson, () => { preview.value = undefined; }, { flush: "sync" });
watch(term, () => {
  schedule.value = undefined;
  check.value = undefined;
  scheduleJson.value = "";
}, { flush: "sync" });

async function run(task: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  success.value = "";
  try { await task(); }
  catch (cause) {
    error.value = cause instanceof Error ? cause.message : "操作失败。";
    if (cause instanceof AdminError && cause.status === 409) error.value += " 请核对冲突或刷新版本后重试。";
  } finally { busy.value = false; }
}
async function loadPlans() {
  if (!major.value || !Number.isInteger(year.value) || year.value < 1900 || year.value > 9999) {
    throw new Error("请输入专业代码与四位入学年份。");
  }
  plans.value = await props.request<Plan[]>(plansPath + "?" +
    new URLSearchParams({ majorCode: major.value, gradeYear: String(year.value) }));
}
function publish(plan: Plan) {
  return run(async () => {
    const basePlanId = plans.value?.find(item => item.status === "PUBLISHED")?.id ?? 0;
    await props.request(plansPath + "/" + plan.id + "/publish", json("POST", { basePlanId }));
    success.value = "培养方案已发布。";
    await loadPlans();
  });
}
function importPlan(commit = false) {
  return run(async () => {
    if (commit && !preview.value) return;
    const payload = readJson(draftJson.value);
    if (!commit) {
      preview.value = await props.request(plansPath + "/preview", json("POST", payload));
      return;
    }
    const result = await props.request<{ draft: { id: Id }; reused: boolean }>(plansPath, json("POST", payload));
    success.value = (result.reused ? "已复用草稿 " : "草稿已登记 ") + result.draft.id;
    draftDetail.value = await props.request(plansPath + "/" + result.draft.id);
  });
}
async function loadPrereq() {
  if (!course.value) throw new Error("请输入课程代码。");
  prerequisiteVersion.value = undefined;
  const target = course.value;
  const data = await props.request<{ version: Id; prerequisiteCourseCodes: string[] }>(
    academic + "/courses/" + encodeURIComponent(target) + "/prerequisites");
  prereqCourse.value = target;
  prerequisiteVersion.value = data.version;
  prereqCodes.value = data.prerequisiteCourseCodes.join(", ");
}
function savePrereq() {
  return run(async () => {
    if (prerequisiteVersion.value === undefined || course.value !== prereqCourse.value) return;
    await props.request(academic + "/courses/" + encodeURIComponent(prereqCourse.value) + "/prerequisites",
      json("PUT", { baseVersion: prerequisiteVersion.value, prerequisiteCourseCodes: splitCodes(prereqCodes.value) }));
    await loadPrereq();
    success.value = "先修规则已保存。";
  });
}
async function loadTasks(page = 1) {
  if (!term.value) throw new Error("请输入学期代码。");
  const query = new URLSearchParams({ termCode: term.value, page: String(page), size: "20" });
  if (course.value) query.set("courseCode", course.value);
  tasks.value = await props.request<Page<Task>>(tasksPath + "?" + query);
}
async function loadTask(id: Id) {
  selectedClass.value = undefined;
  taskDetail.value = await props.request<TaskDetail>(tasksPath + "/" + id);
}
function editClass(row: TeachingClass) {
  selectedClass.value = row;
  capacity.value = row.section.capacity;
  teachers.value = row.section.teacherCodes.join(", ");
  majors.value = row.section.majorCodes.join(", ");
  priority.value = row.section.majorPriority ?? "";
  meetings.value = formatJson(row.section.meetings);
}
function saveClass() {
  return run(async () => {
    const task = taskDetail.value;
    const row = selectedClass.value;
    if (!task || !row) return;
    const items = readJson(meetings.value);
    if (!Array.isArray(items)) throw new Error("上课安排应为 JSON 数组。");
    await props.request(tasksPath + "/" + task.task.id + "/classes/" + row.id, json("PUT", {
      baseVersion: row.version, capacity: capacity.value, teacherCodes: splitCodes(teachers.value),
      majorCodes: splitCodes(majors.value), majorPriority: priority.value || null, meetings: items
    }));
    success.value = "教学班已保存。";
    await loadTask(task.task.id);
  });
}
async function loadSchedule() {
  if (!term.value) throw new Error("请输入学期代码。");
  const path = schedulePath + "/" + encodeURIComponent(term.value) + "/draft";
  try {
    schedule.value = await props.request<Draft>(path);
  } catch (cause) {
    if (!(cause instanceof AdminError) || cause.status !== 404) throw cause;
    schedule.value = { revision: 0, publishedRevision: null, plan: null };
  }
  termLoaded.value = term.value;
  scheduleJson.value = schedule.value.plan === null ? "" : formatJson(schedule.value.plan);
  check.value = undefined;
}
function saveSchedule() {
  return run(async () => {
    if (!schedule.value || term.value !== termLoaded.value) return;
    const plan = readJson(scheduleJson.value);
    const draft = await props.request<Draft>(schedulePath + "/" + encodeURIComponent(termLoaded.value) + "/draft",
      json("PUT", { baseRevision: schedule.value.revision, plan }));
    schedule.value = draft;
    scheduleJson.value = formatJson(draft.plan);
    check.value = undefined;
    success.value = "排课草稿已保存。";
  });
}
function checkSchedule(publish = false) {
  return run(async () => {
    if (!schedule.value || term.value !== termLoaded.value || !schedule.value.revision) return;
    const revision = integer(String(schedule.value.revision));
    const focus = { termCode: termLoaded.value, revision };
    try {
      if (publish) {
        const result = await props.request<{ publication: { revision: Id }; check: Check }>(
          schedulePath + "/publish", json("POST", focus));
        check.value = result.check;
        schedule.value.publishedRevision = result.publication.revision;
        success.value = "已发布课表版本 " + result.publication.revision;
      } else check.value = await props.request<Check>(schedulePath + "/check", json("POST", focus));
    } catch (cause) {
      if (cause instanceof AdminError && cause.data && typeof cause.data === "object" && "check" in cause.data) {
        check.value = (cause.data as { check: Check }).check;
      }
      throw cause;
    }
  });
}
</script>

<template>
  <section class="admin-workflow">
    <template v-if="mode === 'curriculum'">
      <h3>培养方案与先修关系</h3>
      <form class="admin-fields" @submit.prevent="run(loadPlans)">
        <label>专业代码<input v-model.trim="major" :disabled="busy" required></label>
        <label>入学年份<input v-model.number="year" :disabled="busy" type="number" min="1900" max="9999" required></label>
        <button :disabled="busy">查询版本</button>
      </form>
      <p v-if="plans && !plans.length">暂无培养方案版本。</p>
      <ul v-if="plans">
        <li v-for="plan in plans" :key="String(plan.id)">
          {{ plan.planVersion }} · {{ plan.status }}
          <button :disabled="busy" @click="run(async () => { draftDetail = await request(plansPath + '/' + plan.id); })">查看详情</button>
          <button v-if="plan.status === 'DRAFT'" :disabled="busy" @click="publish(plan)">发布此版本</button>
        </li>
      </ul>
      <details v-if="draftDetail"><summary>培养方案详情</summary><pre>{{ formatJson(draftDetail) }}</pre></details>
      <form class="admin-fields" @submit.prevent="importPlan()">
        <label>培养方案草稿 JSON<textarea v-model="draftJson" required rows="7" :disabled="busy"></textarea></label>
        <div class="academic-actions"><button :disabled="busy">预览草稿</button>
          <button type="button" :disabled="busy || !preview" @click="importPlan(true)">登记草稿</button>
        </div>
      </form>
      <pre v-if="preview">{{ formatJson(preview) }}</pre>
      <form class="admin-fields" @submit.prevent="run(loadPrereq)">
        <label>课程代码<input v-model.trim="course" required :disabled="busy"></label>
        <button :disabled="busy">查询先修</button>
        <label v-if="prerequisiteVersion !== undefined">先修课代码（逗号分隔）
          <input v-model.trim="prereqCodes" :disabled="busy || prereqCourse !== course">
        </label>
        <button v-if="prerequisiteVersion !== undefined" type="button" :disabled="busy || prereqCourse !== course" @click="savePrereq">保存先修配置</button>
      </form>
    </template>
    <template v-else-if="mode === 'teaching'">
      <h3>教学任务与教学班</h3>
      <form class="admin-fields" @submit.prevent="run(() => loadTasks())">
        <label>学期代码<input v-model.trim="term" required :disabled="busy"></label>
        <label>课程代码（选填）<input v-model.trim="course" :disabled="busy"></label>
        <button :disabled="busy">查询教学任务</button>
      </form>
      <p v-if="tasks && !tasks.items.length">暂无教学任务。</p>
      <template v-if="tasks">
        <ul><li v-for="item in tasks.items" :key="String(item.id)">
          <button :disabled="busy" @click="run(() => loadTask(item.id))">{{ item.courseCode }} · {{ item.courseName }}</button> {{ item.status }}
        </li></ul>
        <div class="academic-actions">
          <button :disabled="busy || tasks.page <= 1" @click="run(() => loadTasks(tasks!.page - 1))">上一页</button>
          <button :disabled="busy || tasks.page * tasks.size >= tasks.total" @click="run(() => loadTasks(tasks!.page + 1))">下一页</button>
        </div>
      </template>
      <p v-if="taskDetail">正在维护 {{ taskDetail.task.courseName }}</p>
      <ul v-if="taskDetail"><li v-for="item in taskDetail.classes" :key="String(item.id)">
        <button :disabled="busy" @click="editClass(item)">编辑教学班 {{ item.id }}</button> 容量 {{ item.section.capacity }} · 版本 {{ item.version }}
      </li></ul>
      <form v-if="selectedClass" class="admin-fields" @submit.prevent="saveClass">
        <label>容量<input v-model.number="capacity" type="number" min="0" step="1" required :disabled="busy"></label>
        <label>教师代码（逗号分隔）<input v-model.trim="teachers" :disabled="busy"></label>
        <label>面向专业代码（逗号分隔）<input v-model.trim="majors" :disabled="busy"></label>
        <label>优先专业说明<input v-model.trim="priority" maxlength="500" :disabled="busy"></label>
        <label>上课安排 JSON<textarea v-model="meetings" rows="7" required :disabled="busy"></textarea></label>
        <button :disabled="busy">保存教学班</button>
      </form>
    </template>
    <template v-else>
      <h3>排课草稿与发布</h3>
      <form class="admin-fields" @submit.prevent="run(loadSchedule)">
        <label>学期代码<input v-model.trim="term" required :disabled="busy"></label>
        <button :disabled="busy">读取排课草稿</button>
      </form>
      <template v-if="schedule">
        <p>草稿版本 {{ schedule.revision }} · 已发布版本 {{ schedule.publishedRevision ?? "未发布" }}</p>
        <form class="admin-fields" @submit.prevent="saveSchedule">
          <label>排课计划 JSON<textarea v-model="scheduleJson" rows="10" required :disabled="busy"></textarea></label>
          <button :disabled="busy">保存排课草稿</button>
        </form>
        <div class="academic-actions">
          <button :disabled="busy || !schedule.revision" @click="checkSchedule()">检查已保存草稿</button>
          <button :disabled="busy || !schedule.revision" @click="checkSchedule(true)">发布已保存草稿</button>
        </div>
        <p v-if="check && !check.conflicts.length" role="status">此版本未发现排课冲突。</p>
        <ul v-if="check?.conflicts.length">
          <li v-for="(item, i) in check.conflicts" :key="i">
            {{ item.code }} · 教学班 {{ item.teachingClassId ?? "—" }} / {{ item.otherClassId ?? "—" }}
            · {{ item.date ?? "—" }} · 节次 {{ item.period ?? "—" }} · {{ item.resourceCode ?? "—" }}
          </li>
        </ul>
      </template>
      <PublishedWeek :term-code="term" :revision="schedule?.publishedRevision" :request="request" />
    </template>
    <p v-if="busy" role="status">处理中…</p><p v-if="error" role="alert">{{ error }}</p><p v-if="success" role="status">{{ success }}</p>
  </section>
</template>
