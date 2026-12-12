<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { errorMessage, RequestError } from "./api";
import { useSession } from "./session";
import { validId } from "./firstRound";
import { retainAvailableRound } from "./roundSelection";

const props = defineProps<{ mode: "first" | "realtime" }>();
const root = "/api/v1/enrollment";
const session = useSession();
const round = ref("");
const route = useRoute();
const selectedClass = route.query.teachingClassId;
const inputTerm = route.query.termCode;
const termCode = ref(typeof inputTerm === "string" ? inputTerm : "");
interface Term { id: number | bigint; code: string; name: string }
interface RoundOption { id: number | bigint; phase?: "SECOND" | "ADJUST"; opensAt: string; closesAt: string }
const terms = ref<Term[]>([]);
const rounds = ref<RoundOption[]>([]);
const roundError = ref("");
const loadingRounds = ref(false);
const classId = ref(typeof selectedClass === "string" && validId(selectedClass) ? selectedClass : "");
const enrollment = ref("");
const requestId = ref("");
const busy = ref(false);
const error = ref("");
const notice = ref("");
const trace = ref("");
interface Intent { roundId: number | bigint; teachingClassId: number | bigint; ruleVersion: number | bigint; status: string; submittedAt: string }
interface Result { published: boolean; outcomes: { teachingClassId: number | bigint; status: string; reason: string }[] }
interface Receipt { requestId: string; teachingClassId: number | bigint; status: string; enrollmentId: string | null; releaseAt: string | null }
const intent = ref<Intent>();
const result = ref<Result>();
const receipt = ref<Receipt>();
watch(round, () => {
  if (props.mode !== "first") return;
  intent.value = undefined;
  result.value = undefined;
});
const pendingKeys = new Map<string, string>();
const statusLabels: Record<string, string> = {
  ACCEPTED: "已受理，等待确认", PROCESSING: "处理中", CONFIRMED: "已确认",
  REJECTED: "已拒绝", NEED_RECONCILE: "待对账，请稍后查询", ADMITTED: "已录取", WAITLISTED: "候补中"
};

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  notice.value = "";
  trace.value = "";
  try { await action(); }
  catch (failure) {
    if (failure instanceof RequestError && failure.status === 429) {
      notice.value = "请求过于频繁，请稍后重试。";
    }
    error.value = errorMessage(failure);
  } finally { busy.value = false; }
}
async function loadRounds() {
  if (loadingRounds.value || !session.has("enrollment:read")) return;
  loadingRounds.value = true;
  roundError.value = "";
  rounds.value = [];
  try {
    if (!terms.value.length) terms.value = (await session.api<Term[]>("/api/v1/terms")).data;
    termCode.value ||= terms.value[0]?.code ?? "";
    const term = terms.value.find(item => item.code === termCode.value);
    if (!term) {
      round.value = "";
      return;
    }
    let nextRounds: RoundOption[];
    if (props.mode === "first") {
      const query = new URLSearchParams({ termId: String(term.id), limit: "100" });
      nextRounds = (await session.api<RoundOption[]>(root + "/first-rounds?" + query)).data;
    } else {
      const query = new URLSearchParams({ termCode: term.code });
      if (validId(classId.value)) query.set("teachingClassId", classId.value);
      nextRounds = (await session.api<RoundOption[]>(root + "/realtime-rounds?" + query)).data;
    }
    rounds.value = nextRounds;
    round.value = retainAvailableRound(round.value, nextRounds);
  } catch (failure) {
    roundError.value = errorMessage(failure);
  } finally { loadingRounds.value = false; }
}

function selectTerm() {
  round.value = "";
  classId.value = "";
  intent.value = undefined;
  result.value = undefined;
  void loadRounds();
}

function roundLabel(item: RoundOption) {
  const phase = item.phase === "SECOND" ? "第二次选课 · " : item.phase === "ADJUST" ? "补选 · " : "";
  const format = new Intl.DateTimeFormat("zh-CN", { dateStyle: "short", timeStyle: "short" });
  return phase + item.id + " · " + format.format(new Date(item.opensAt)) + " 至 " + format.format(new Date(item.closesAt));
}
onMounted(loadRounds);

function positive(value: string, label: string) {
  if (!validId(value)) throw new Error("请输入有效的" + label + "。");
  return BigInt(value);
}
function identifier(value: string) {
  if (!/^[a-zA-Z0-9._-]{1,128}$/.test(value)) throw new Error("请输入有效的记录编号。");
  return value;
}
function submitIntent() {
  return run(async () => {
    intent.value = undefined;
    const roundId = positive(round.value, "轮次编号");
    const teachingClassId = positive(classId.value, "教学班编号");
    const response = await session.api<Intent>(root + "/intents", { method: "POST", body: { roundId, teachingClassId } });
    if (response.data.status !== "SUBMITTED" || String(response.data.roundId) !== String(roundId) ||
      String(response.data.teachingClassId) !== String(teachingClassId)) throw new Error("回执与请求不一致，请重试原志愿。");
    intent.value = response.data;
    trace.value = response.traceId;
  });
}
function readResults() {
  return run(async () => {
    result.value = (await session.api<Result>(`${root}/first-rounds/${positive(round.value, "轮次编号")}/results`)).data;
  });
}
function showReceipt(data: Receipt, traceId: string) {
  receipt.value = data;
  requestId.value = data.requestId;
  trace.value = traceId;
  if (data.enrollmentId) enrollment.value = data.enrollmentId;
}
function command(operation: "registrations" | "waitlist" | "waitlist/cancellations" | "withdrawals") {
  return run(async () => {
    const roundId = positive(round.value, "轮次编号");
    const target = operation === "withdrawals" ? identifier(enrollment.value) : positive(classId.value, "教学班编号");
    const fingerprint = `${operation}/${roundId}/${target}`;
    const key = pendingKeys.get(fingerprint) ?? crypto.randomUUID();
    pendingKeys.set(fingerprint, key);
    receipt.value = undefined;
    try {
      const { data, traceId } = await session.api<Receipt>(`${root}/${operation}`, {
        method: "POST", headers: { "Idempotency-Key": key },
        body: operation === "withdrawals" ? { roundId, enrollmentId: target } : { roundId, teachingClassId: target }
      });
      pendingKeys.delete(fingerprint);
      showReceipt(data, traceId);
    } catch (failure) {
      if (failure instanceof RequestError && failure.status > 0 && failure.status < 500 && failure.status !== 429) {
        pendingKeys.delete(fingerprint);
      }
      if (failure instanceof RequestError && (failure.status === 0 || failure.status >= 500)) {
        notice.value = "结果待确认。用相同编号重试同一操作将沿用原请求键。";
      }
      throw failure;
    }
  });
}
function readStatus() {
  return run(async () => {
    const id = identifier(requestId.value);
    receipt.value = undefined;
    const { data, traceId } = await session.api<Receipt>(`${root}/requests/${encodeURIComponent(id)}`);
    showReceipt(data, traceId);
  });
}
function membership() {
  return run(async () => {
    const { data } = await session.api<{ waiting: boolean }>(
      `${root}/waitlist/${positive(round.value, "轮次编号")}/${positive(classId.value, "教学班编号")}`);
    notice.value = data.waiting ? "当前已加入候补。" : "当前未加入候补。";
  });
}
</script>

<template>
  <section class="panel">
    <h2>{{ props.mode === "first" ? "第一次选课志愿" : "实时选课与候补" }}</h2>
    <template v-if="session.has('enrollment:read')">
      <div v-if="terms.length" class="fields">
        <label>学期
          <select v-model="termCode" :disabled="busy || loadingRounds" @change="selectTerm">
            <option v-for="term in terms" :key="term.code" :value="term.code">{{ term.name }}</option>
          </select>
        </label>
        <label v-if="rounds.length">已配置轮次
          <select v-model="round" :disabled="busy || loadingRounds">
            <option value="">请选择轮次</option>
            <option v-for="item in rounds" :key="String(item.id)" :value="String(item.id)">
              {{ roundLabel(item) }}
            </option>
          </select>
        </label>
      </div>
      <p v-if="loadingRounds" role="status">正在读取轮次…</p>
      <p v-else-if="roundError" role="alert">{{ roundError }}<button :disabled="busy" @click="loadRounds">重新查询轮次</button></p>
      <p v-else-if="terms.length && !rounds.length">当前查询没有适用的轮次。</p>
      <p v-else-if="!terms.length">暂无可查询学期。</p>
      <button v-if="props.mode === 'realtime' && terms.length && !roundError"
        type="button" :disabled="busy || loadingRounds" @click="loadRounds">按当前班次查询轮次</button>
    </template>
    <div class="fields">
      <label>轮次编号<input v-model.trim="round" inputmode="numeric" :disabled="busy"></label>
      <label>教学班编号<input v-model.trim="classId" inputmode="numeric" :disabled="busy"></label>
    </div>
    <p v-if="!session.has('enrollment:write')">当前账号无选课写入权限。</p>
    <div class="actions">
      <template v-if="props.mode === 'first'">
        <button :disabled="busy || !session.has('enrollment:write')" @click="submitIntent">提交志愿</button>
        <button :disabled="busy || !session.has('enrollment:read')" @click="readResults">查询录取结果</button>
      </template>
      <template v-else>
        <button :disabled="busy || !session.has('enrollment:write')" @click="command('registrations')">实时选课</button>
        <button :disabled="busy || !session.has('enrollment:write')" @click="command('waitlist')">加入候补</button>
        <button :disabled="busy || !session.has('enrollment:write')" @click="command('waitlist/cancellations')">取消候补</button>
        <button :disabled="busy || !session.has('enrollment:read')" @click="membership">查询候补状态</button>
      </template>
    </div>
    <template v-if="props.mode === 'realtime'">
      <div class="fields">
        <label>选课记录编号<input v-model.trim="enrollment" :disabled="busy"></label>
        <label>请求编号<input v-model.trim="requestId" :disabled="busy"></label>
      </div>
      <div class="actions">
        <button :disabled="busy || !session.has('enrollment:write')" @click="command('withdrawals')">退课</button>
        <button :disabled="busy || !session.has('enrollment:read')" @click="readStatus">查询请求状态</button>
      </div>
    </template>
    <div aria-live="polite">
      <p v-if="busy">请求处理中…</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="notice">{{ notice }}</p>
      <template v-if="intent">
        <strong>{{ result?.published ? "志愿已提交" : "志愿已提交，等待结果发布" }}</strong>
        <p>轮次 {{ intent.roundId }} · 教学班 {{ intent.teachingClassId }} · 规则版本 {{ intent.ruleVersion }} · 首次受理 {{ intent.submittedAt }}</p>
      </template>
      <template v-if="result">
        <p v-if="!result.published">录取结果尚未发布。</p>
        <p v-else-if="!result.outcomes.length">本轮暂无录取结果。</p>
        <ul v-else>
          <li v-for="outcome in result.outcomes" :key="String(outcome.teachingClassId)">
            教学班 {{ outcome.teachingClassId }} · {{ statusLabels[outcome.status] || outcome.status }} · {{ outcome.reason }}
          </li>
        </ul>
      </template>
      <template v-if="receipt">
        <strong>{{ statusLabels[receipt.status] || receipt.status }}（{{ receipt.status }}）</strong>
        <p>请求编号 {{ receipt.requestId }} · 教学班 {{ receipt.teachingClassId }}</p>
        <p v-if="receipt.releaseAt">名额释放时间 {{ receipt.releaseAt }}</p>
      </template>
      <p v-if="trace">追踪号 {{ trace }}</p>
    </div>
  </section>
</template>
