<script setup lang="ts">
import { ref, watch } from "vue";
import { AdminError } from "./adminApi";
import type { AdminRequest, Id, Page } from "./adminApi";
const props = defineProps<{ termCode: string; revision?: Id | null; request: AdminRequest }>();
interface Lesson {
  teachingClassId: Id;
  courseCode: string;
  courseName: string;
  date: string;
  firstPeriod: number;
  lastPeriod: number;
  startsAt: string;
  endsAt: string;
  roomCode: string;
  campusCode: string;
}
interface Week { termCode: string; revision: Id; week: number; lessons: Page<Lesson> }
const week = ref(1);
const course = ref("");
const data = ref<Week>();
const busy = ref(false);
const error = ref("");
let sequence = 0;

watch(() => [props.termCode, props.revision], () => {
  sequence++;
  busy.value = false;
  error.value = "";
  data.value = undefined;
});
async function load(page = 1) {
  if (busy.value || !props.termCode || !Number.isInteger(week.value) || week.value < 1 || week.value > 53) return;
  const current = ++sequence;
  busy.value = true;
  error.value = "";
  data.value = undefined;
  try {
    const query = new URLSearchParams({ week: String(week.value), courseCode: course.value, page: String(page) });
    const result = await props.request<Week>(
      "/api/v1/admin/schedule/" + encodeURIComponent(props.termCode) + "/published-week?" + query);
    if (current === sequence) data.value = result;
  } catch (failure) {
    if (current !== sequence) return;
    error.value = failure instanceof AdminError && failure.status === 404
      ? "该学期暂无已发布课表。"
      : failure instanceof Error ? failure.message : "课表查询失败，请重试。";
  } finally {
    if (current === sequence) busy.value = false;
  }
}
function shift(delta: number) {
  week.value += delta;
  void load();
}
</script>

<template>
  <section aria-label="教务周课表">
    <h3>已发布周课表</h3>
    <p v-if="!termCode">请输入学期代码。</p>
    <form class="admin-fields" @submit.prevent="load()">
      <label>周次<input v-model.number="week" type="number" required min="1" max="53" :disabled="busy"></label>
      <label>课程代码（选填）<input v-model.trim="course" maxlength="64" :disabled="busy"></label>
      <div class="academic-actions">
        <button :disabled="busy || !termCode">查询周课表</button>
        <button type="button" :disabled="busy || !termCode || week <= 1" @click="shift(-1)">上一周</button>
        <button type="button" :disabled="busy || !termCode || week >= 53" @click="shift(1)">下一周</button>
      </div>
    </form>
    <p v-if="busy" role="status">正在读取周课表…</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <template v-if="data">
      <p>{{ data.termCode }} · 第 {{ data.week }} 周 · 发布版本 {{ data.revision }}</p>
      <p v-if="!data.lessons.items.length">本周没有符合条件的课程安排。</p>
      <ul v-else class="published-lessons">
        <li v-for="lesson in data.lessons.items" :key="[lesson.teachingClassId, lesson.date, lesson.firstPeriod].join('/')">
          <strong>{{ lesson.courseName }}（{{ lesson.courseCode }}）</strong>
          <span>{{ lesson.date }} · 第 {{ lesson.firstPeriod }}–{{ lesson.lastPeriod }} 节 · {{ lesson.startsAt }}–{{ lesson.endsAt }}</span>
          <span>{{ lesson.campusCode }} · {{ lesson.roomCode }} · 教学班 {{ lesson.teachingClassId }}</span>
        </li>
      </ul>
      <div class="academic-actions">
        <button :disabled="busy || data.lessons.page <= 1" @click="load(data.lessons.page - 1)">上一页</button>
        <button :disabled="busy || data.lessons.page * data.lessons.size >= data.lessons.total" @click="load(data.lessons.page + 1)">下一页</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.published-lessons { display: grid; gap: .65rem; padding: 0; list-style: none; }
.published-lessons li { display: grid; gap: .3rem; padding: .75rem; border: 1px solid #d4dbe0; overflow-wrap: anywhere; }
</style>
