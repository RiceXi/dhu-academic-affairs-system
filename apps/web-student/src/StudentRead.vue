<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { errorMessage, RequestError } from "./api";
import { useSession } from "./session";
import TimetableGrid from "./TimetableGrid.vue";
import type { Timetable } from "./timetable";
const props = defineProps<{ kind: "curriculum" | "timetable" }>();
interface Course { courseCode: string; courseName: string; credits: number; suggestedTerm: string }
interface Plan { version: { planVersion: string }; courses: Course[] }
const session = useSession();
const term = ref("");
const week = ref(1);
const plan = ref<Plan>();
const timetable = ref<Timetable>();
const busy = ref(false);
const error = ref("");
const queried = ref(false);
const curriculum = computed(() => props.kind === "curriculum");
async function load() {
  if (busy.value || (!curriculum.value && (!term.value || !Number.isInteger(week.value) || week.value < 1 || week.value > 53))) return;
  busy.value = true;
  queried.value = true;
  error.value = "";
  plan.value = undefined;
  timetable.value = undefined;
  try {
    if (curriculum.value) plan.value = (await session.api<Plan>("/api/v1/curriculum/me")).data;
    else {
      const query = new URLSearchParams({ termCode: term.value, week: String(week.value) });
      timetable.value = (await session.api<Timetable>("/api/v1/timetables/me?" + query)).data;
    }
  } catch (failure) {
    error.value = failure instanceof RequestError && failure.status === 404
      ? curriculum.value ? "暂未查询到适用于你的已发布培养方案。" : "该学期暂无已发布课表。"
      : errorMessage(failure);
  } finally {
    busy.value = false;
  }
}
function move(delta: number) {
  week.value += delta;
  void load();
}
watch(() => props.kind, () => { if (curriculum.value) void load(); }, { immediate: true });
</script>

<template>
  <section class="panel">
    <h2>{{ curriculum ? "培养方案" : session.has("ROLE_TEACHER") ? "教师课表" : "个人课表" }}</h2>
    <button v-if="curriculum" :disabled="busy" @click="load">刷新培养方案</button>
    <form v-else @submit.prevent="load">
      <label>学期代码<input v-model.trim="term" required :disabled="busy"></label>
      <label>周次<input v-model.number="week" type="number" min="1" max="53" required :disabled="busy"></label>
      <button :disabled="busy">查询</button>
    </form>
    <div v-if="!curriculum && queried" class="actions">
      <button :disabled="busy || week <= 1" @click="move(-1)">上一周</button>
      <button :disabled="busy || !term || week >= 53" @click="move(1)">下一周</button>
    </div>
    <p v-if="busy" role="status">加载中…</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <template v-if="plan">
      <p>已发布版本 {{ plan.version.planVersion }}</p>
      <p v-if="!plan.courses.length">培养方案暂无课程。</p>
      <ul v-else class="records">
        <li v-for="(course, index) in plan.courses" :key="index">
          <strong>{{ course.courseName }}</strong> · {{ course.courseCode }} · {{ course.credits }} 学分 · {{ course.suggestedTerm }}
        </li>
      </ul>
    </template>
    <template v-if="timetable">
      <p>{{ timetable.termCode }} · 第 {{ timetable.week }} 周 · 发布版 {{ timetable.revision }}</p>
      <TimetableGrid :lessons="timetable.lessons" :changes="timetable.changes" />
    </template>
  </section>
</template>
