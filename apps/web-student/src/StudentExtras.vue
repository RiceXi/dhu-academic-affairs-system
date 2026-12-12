<script setup lang="ts">
import { onMounted, ref } from "vue";
import { errorMessage } from "./api";
import { useSession } from "./session";

interface Notice { id: number | bigint; termCode: string; title: string; body: string; publishedAt: string }
interface Page { items: Notice[]; total: number | bigint; page: number; size: number }
interface Term { code: string; name: string }
interface Textbook {
  teachingClassId: number | bigint;
  courseCode: string;
  courseName: string;
  selectionNo: string | null;
  classNo: string | null;
  wantsTextbook: boolean | null;
}

const props = defineProps<{ mode: "notices" | "textbooks" }>();
const session = useSession();
const notices = ref<Page>();
const textbooks = ref<Textbook[]>();
const terms = ref<Term[]>();
const term = ref("");
const filter = ref("");
const appliedFilter = ref("");
const busy = ref(false);
const error = ref("");
const status = ref("");

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  status.value = "";
  try { await action(); }
  catch (cause) { error.value = errorMessage(cause); }
  finally { busy.value = false; }
}

function loadNotices(page = 1, code = filter.value) {
  return run(async () => {
    notices.value = undefined;
    const query = new URLSearchParams({ termCode: code, page: String(page) });
    notices.value = (await session.api<Page>("/api/v1/notices?" + query)).data;
    appliedFilter.value = code;
  });
}

function loadTextbooks() {
  return run(async () => {
    if (!terms.value) terms.value = (await session.api<Term[]>("/api/v1/terms")).data;
    if (!term.value || !terms.value.some(item => item.code === term.value)) term.value = terms.value[0]?.code ?? "";
    textbooks.value = undefined;
    if (!term.value) return;
    const query = new URLSearchParams({ termCode: term.value });
    textbooks.value = (await session.api<Textbook[]>("/api/v1/textbooks/me?" + query)).data;
  });
}

function save(book: Textbook, wantsTextbook: boolean) {
  return run(async () => {
    const { data } = await session.api<{ wantsTextbook: boolean }>(
      "/api/v1/textbooks/me/" + book.teachingClassId, { method: "PUT", body: { wantsTextbook } });
    book.wantsTextbook = data.wantsTextbook;
    status.value = book.courseName + "的教材意向已保存。";
  });
}

onMounted(() => props.mode === "notices" ? loadNotices() : loadTextbooks());
</script>

<template>
  <section class="panel extras">
    <template v-if="mode === 'notices'">
      <h2>教务公告</h2>
      <form class="actions" @submit.prevent="loadNotices()">
        <label>学期代码（选填）<input v-model.trim="filter" maxlength="40" :disabled="busy"></label>
        <button :disabled="busy">查询公告</button>
      </form>
      <template v-if="notices">
        <p v-if="!notices.items.length">暂无已发布公告。</p>
        <article v-for="notice in notices.items" :key="String(notice.id)">
          <h3>{{ notice.title }}</h3>
          <p>{{ notice.termCode }} · <time :datetime="notice.publishedAt">{{ new Date(notice.publishedAt).toLocaleString() }}</time></p>
          <p class="notice-body">{{ notice.body }}</p>
        </article>
        <nav class="actions" aria-label="公告分页">
          <button :disabled="busy || notices.page <= 1" @click="loadNotices(notices.page - 1, appliedFilter)">上一页</button>
          <button :disabled="busy || notices.page * notices.size >= notices.total"
            @click="loadNotices(notices.page + 1, appliedFilter)">下一页</button>
        </nav>
      </template>
    </template>
    <template v-else>
      <h2>教材意向</h2>
      <form class="actions" @submit.prevent="loadTextbooks">
        <label>学期<select v-model="term" :disabled="busy || !terms?.length" @change="textbooks = undefined">
          <option v-for="item in terms" :key="item.code" :value="item.code">{{ item.name }}</option>
        </select></label>
        <button :disabled="busy">查询教材意向</button>
      </form>
      <p v-if="terms && !terms.length">暂无可查询的学期。</p>
      <p v-if="textbooks && !textbooks.length">该学期暂无已确认选课的教学班。</p>
      <article v-for="book in textbooks" :key="String(book.teachingClassId)">
        <h3>{{ book.courseName }}</h3>
        <p>{{ book.courseCode }} · 教学班 {{ book.selectionNo ?? book.classNo }}</p>
        <p>当前意向 {{ book.wantsTextbook === null ? "未登记" : book.wantsTextbook ? "需要教材" : "不需要教材" }}</p>
        <div class="actions">
          <button :disabled="busy" :aria-pressed="book.wantsTextbook === true" @click="save(book, true)">需要教材</button>
          <button :disabled="busy" :aria-pressed="book.wantsTextbook === false" @click="save(book, false)">不需要教材</button>
        </div>
      </article>
    </template>
    <p v-if="busy" role="status">正在处理…</p>
    <p v-if="status" role="status">{{ status }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.extras { overflow-wrap: anywhere; }
.extras article { padding-block: .5rem; border-block-end: 1px solid #d4dbe0; }
.extras article h3 { margin-block: .5rem; }
.extras select { max-width: 100%; }
.notice-body { white-space: pre-wrap; }
</style>
