<script setup lang="ts">
import { onMounted, ref } from "vue";
import { RouterLink } from "vue-router";
import { errorMessage } from "./api";
import { useSession } from "./session";

interface Term { id: number | bigint; code: string; name: string }
interface Page<T> { items: T[]; total: number | bigint; page: number; size: number }
interface Offering { courseCode: string; courseName: string; department: string; credits: number | null }
interface TeachingClass {
  teachingClassId: number | bigint;
  selectionNo: string | null;
  classNo: string | null;
  capacity: number;
  department: string;
}

const session = useSession();
const terms = ref<Term[]>();
const termCode = ref("");
const keyword = ref("");
const appliedKeyword = ref("");
const courses = ref<Page<Offering>>();
const selected = ref<Offering>();
const classes = ref<Page<TeachingClass>>();
const busy = ref(false);
const error = ref("");

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try { await action(); }
  catch (failure) { error.value = errorMessage(failure); }
  finally { busy.value = false; }
}

async function queryCourses(page = 1, search = keyword.value) {
  if (!termCode.value) return;
  const query = new URLSearchParams({ termCode: termCode.value, keyword: search, page: String(page) });
  courses.value = (await session.api<Page<Offering>>("/api/v1/courses?" + query)).data;
  appliedKeyword.value = search;
}

function loadTerms() {
  return run(async () => {
    terms.value = (await session.api<Term[]>("/api/v1/terms")).data;
    if (!terms.value.some(term => term.code === termCode.value)) termCode.value = terms.value[0]?.code ?? "";
    courses.value = undefined;
    classes.value = undefined;
    selected.value = undefined;
    await queryCourses();
  });
}

function search() {
  return run(async () => {
    courses.value = undefined;
    classes.value = undefined;
    selected.value = undefined;
    await queryCourses();
  });
}

function queryClasses(course: Offering, page = 1) {
  return run(async () => {
    classes.value = undefined;
    selected.value = course;
    const query = new URLSearchParams({ termCode: termCode.value, courseCode: course.courseCode, page: String(page) });
    classes.value = (await session.api<Page<TeachingClass>>("/api/v1/teaching-classes?" + query)).data;
  });
}
onMounted(loadTerms);
</script>

<template>
  <section class="panel">
    <h2>开课查询</h2>
    <p v-if="busy" role="status">加载中…</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="!terms || !terms.length" :disabled="busy" @click="loadTerms">重新获取学期</button>
    <p v-if="terms && !terms.length">暂无可查询学期。</p>
    <form v-if="terms?.length" @submit.prevent="search">
      <label>学期<select v-model="termCode" :disabled="busy" @change="search">
        <option v-for="term in terms" :key="term.code" :value="term.code">{{ term.name }}（{{ term.code }}）</option>
      </select></label>
      <label>课程名称或编号<input v-model.trim="keyword" :disabled="busy" maxlength="100"></label>
      <button :disabled="busy">查询开课</button>
    </form>
    <p v-if="courses && !courses.items.length">本学期没有符合条件的课程。</p>
    <template v-if="courses?.items.length">
      <ul class="records">
        <li v-for="course in courses.items" :key="course.courseCode">
          <button :disabled="busy" @click="queryClasses(course)">{{ course.courseName }}</button>
          {{ course.courseCode }} · {{ course.department }}<span v-if="course.credits !== null"> · {{ course.credits }} 学分</span>
        </li>
      </ul>
      <div class="actions" aria-label="课程分页">
        <button :disabled="busy || courses.page <= 1" @click="run(() => queryCourses(courses!.page - 1, appliedKeyword))">上一页</button>
        <button :disabled="busy || courses.page * courses.size >= courses.total"
          @click="run(() => queryCourses(courses!.page + 1, appliedKeyword))">下一页</button>
      </div>
    </template>
    <section v-if="selected" aria-label="教学班">
      <h3>{{ selected.courseName }}的教学班</h3>
      <p v-if="classes && !classes.items.length">当前没有可查询的教学班。</p>
      <button v-if="error && !classes" :disabled="busy" @click="queryClasses(selected)">重试班次查询</button>
      <p v-if="classes?.items.length">总容量来自教学班配置，提交时由选课服务校验名额与资格。</p>
      <ul v-if="classes" class="records">
        <li v-for="item in classes.items" :key="String(item.teachingClassId)">
          <p>{{ item.department }} · 教学班 {{ item.classNo ?? "—" }} · 选课序号 {{ item.selectionNo ?? "—" }} · 容量 {{ item.capacity }}</p>
          <div class="actions" v-if="session.has('enrollment:write')">
            <RouterLink :to="{ path: '/first-round', query: { teachingClassId: String(item.teachingClassId), termCode } }">填入首次志愿</RouterLink>
            <RouterLink :to="{ path: '/realtime', query: { teachingClassId: String(item.teachingClassId), termCode } }">前往实时选课</RouterLink>
          </div>
        </li>
      </ul>
      <div v-if="classes?.items.length" class="actions" aria-label="教学班分页">
        <button :disabled="busy || classes.page <= 1" @click="queryClasses(selected, classes.page - 1)">上一班次页</button>
        <button :disabled="busy || classes.page * classes.size >= classes.total" @click="queryClasses(selected, classes.page + 1)">下一班次页</button>
      </div>
    </section>
  </section>
</template>

<style scoped>
select { width: 100%; min-width: 0; height: 42px; font: inherit; }
.records li { margin-block: .75rem; overflow-wrap: anywhere; }
</style>
