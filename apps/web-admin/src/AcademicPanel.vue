<script setup lang="ts">
import { computed, ref } from "vue";
import AdminIdentity from "./AdminIdentity.vue";
import AcademicWorkflows from "./AcademicWorkflows.vue";
import CatalogImportPanel from "./CatalogImportPanel.vue";
import AcademicExtras from "./AcademicExtras.vue";
import { AdminError, integer, json, readJson } from "./adminApi";
import type { Id } from "./adminApi";

const resources = [
  { key: "terms", label: "学期" },
  { key: "departments", label: "院系" },
  { key: "majors", label: "专业", parent: "院系" },
  { key: "class-groups", label: "班级", parent: "专业" },
  { key: "students", label: "学生", parent: "班级" },
  { key: "teachers", label: "教师", parent: "院系" }
];

interface ResourceFields {
  code: string;
  name: string;
  active: boolean;
  parentId: Id | null;
  gradeYear: number | null;
  startsOn: string | null;
  endsOn: string | null;
}

interface AcademicRecord extends ResourceFields {
  id: Id;
  version: number;
}

interface Page {
  items: AcademicRecord[];
  total: number;
  page: number;
  size: number;
}

interface Login {
  accessToken: string;
  refreshToken: string;
  user: { authorities: string[] };
}

const token = ref("");
let refreshToken = "";
const authorities = ref<string[]>([]);
const tab = ref("reference");
const parentIdInput = ref("");
const academicWrite = computed(() => authorities.value.includes("academic:write"));
const academicRead = computed(() => authorities.value.includes("academic:read"));
const canReadUsers = computed(() => authorities.value.includes("identity:read"));
const canWriteUsers = computed(() => authorities.value.includes("identity:write"));
const tabs = computed(() => [
  ...(academicWrite.value ? [
    { key: "reference", label: "基础数据" }, { key: "curriculum", label: "培养方案与先修" },
    { key: "teaching", label: "教学任务" }, { key: "schedule", label: "排课发布" }, { key: "import", label: "导入控制台" },
    { key: "notices", label: "发布公告" }
  ] : []),
  ...(academicRead.value ? [{ key: "statistics", label: "教务统计" }] : []),
  ...(canReadUsers.value ? [{ key: "identity", label: "用户和角色" }] : [])
]);
const username = ref("");
const password = ref("");
const busy = ref(false);
const error = ref("");
const status = ref("");
const selected = ref(resources[0].key);
const resource = computed(() => resources.find((item) => item.key === selected.value) ?? resources[0]);
const endpoint = computed(() => "/api/v1/admin/academic/" + resource.value.key);
const filter = ref("");
const appliedFilter = ref("");
const page = ref<Page>({ items: [], total: 0, page: 1, size: 20 });
const editing = ref<AcademicRecord | null>(null);
const form = ref<ResourceFields | null>(null);

async function authorizedResponse(url: string, options: RequestInit = {}): Promise<Response> {
  const headers = new Headers(options.headers);
  if (options.body) headers.set("Content-Type", "application/json");
  if (token.value) headers.set("Authorization", "Bearer " + token.value);

  const response = await fetch(url, { ...options, headers, signal: AbortSignal.timeout(15000) });
  if (response.status === 401 && token.value) {
    resetSession();
    throw new Error("登录已失效，请重新登录。");
  }
  return response;
}

async function jsonResponse<T>(response: Response): Promise<T> {
  const raw = await response.text();
  let body: { code?: string; message?: string; traceId?: string; data?: T } | undefined;
  try { body = readJson(raw) as typeof body; } catch { /* A gateway can return a non-JSON response. */ }
  if (!response.ok || body?.code !== "OK") {
    const message = body?.message ?? (response.status === 413
      ? "请求体超过网关限制，请拆分批次。" : `请求失败（HTTP ${response.status}）`);
    throw new AdminError(response.status, body?.traceId ? `${message}（追踪号 ${body.traceId}）` : message, body?.data);
  }
  return body.data as T;
}

async function request<T>(url: string, options: RequestInit = {}): Promise<T> {
  return jsonResponse<T>(await authorizedResponse(url, options));
}

async function downloadCsv(url: string): Promise<Blob> {
  const response = await authorizedResponse(url);
  if (!response.ok) await jsonResponse(response);
  if (!response.headers.get("Content-Type")?.startsWith("text/csv")) throw new Error("服务器未返回 CSV 文件。");
  return response.blob();
}

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  status.value = "";
  try {
    await action();
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : "请求失败";
  } finally {
    busy.value = false;
  }
}

async function load(pageNumber = 1, code = appliedFilter.value) {
  const query = new URLSearchParams({ page: String(pageNumber), size: String(page.value.size) });
  if (code) query.set("code", code);
  const result = await request<Page>(endpoint.value + "?" + query);
  page.value = result;
  appliedFilter.value = code;
}

function resetSession() {
  token.value = "";
  refreshToken = "";
  authorities.value = [];
  password.value = "";
  page.value = { items: [], total: 0, page: 1, size: 20 };
  appliedFilter.value = "";
  filter.value = "";
  form.value = null;
  editing.value = null;
  status.value = "";
  error.value = "";
}

function logout() {
  return run(async () => {
    const tokenToRevoke = refreshToken;
    resetSession();
    if (tokenToRevoke) await request("/api/v1/auth/logout", json("POST", { refreshToken: tokenToRevoke }));
  });
}

function signIn() {
  return run(async () => {
    const credentials = { username: username.value.trim(), password: password.value };
    password.value = "";
    const result = await request<Login>("/api/v1/auth/login", {
      method: "POST",
      body: JSON.stringify(credentials)
    });
    if (!result.user.authorities.includes("ROLE_ADMIN")) {
      await request("/api/v1/auth/logout", json("POST", { refreshToken: result.refreshToken }));
      throw new Error("此账号没有管理员权限。");
    }
    token.value = result.accessToken;
    refreshToken = result.refreshToken;
    authorities.value = result.user.authorities;
    tab.value = tabs.value[0]?.key ?? "";
    if (academicWrite.value) await load();
  });
}

function openResource(key: string) {
  return run(async () => {
    selected.value = key;
    page.value = { items: [], total: 0, page: 1, size: 20 };
    appliedFilter.value = "";
    filter.value = "";
    form.value = null;
    editing.value = null;
    await load();
  });
}

function openForm(row: AcademicRecord | null) {
  editing.value = row;
  parentIdInput.value = row?.parentId == null ? "" : String(row.parentId);
  error.value = "";
  status.value = "";
  form.value = row ? { ...row } : {
    code: "", name: "", active: true, parentId: null, gradeYear: null, startsOn: null, endsOn: null
  };
}

function save() {
  return run(async () => {
    if (!form.value) return;
    const { code, name, active, gradeYear, startsOn, endsOn } = form.value;
    const parentId = resource.value.parent ? integer(parentIdInput.value) : null;
    const current = editing.value;
    const requestBody = {
      code: code.trim(), name: name.trim(), active, parentId, gradeYear, startsOn, endsOn,
      version: current?.version
    };
    await request<AcademicRecord>(endpoint.value + (current ? "/" + current.id : ""), json(current ? "PUT" : "POST", requestBody));

    form.value = null;
    editing.value = null;
    status.value = "已保存。";
    if (!current) filter.value = requestBody.code;
    await load(current ? page.value.page : 1, current ? appliedFilter.value : requestBody.code);
  });
}
</script>

<template>
  <section id="academic" class="academic-panel" aria-labelledby="academic-heading">
    <header class="academic-toolbar">
      <h2 id="academic-heading">教务管理</h2>
      <button v-if="token" type="button" :disabled="busy" @click="logout">退出登录</button>
    </header>

    <form v-if="!token" class="academic-fields" @submit.prevent="signIn">
      <label>管理员账号<input v-model="username" autocomplete="username" required maxlength="64" /></label>
      <label>密码<input v-model="password" type="password" autocomplete="current-password" required maxlength="128" /></label>
      <button type="submit" :disabled="busy">登录</button>
    </form>

    <template v-else>
      <nav class="academic-actions" aria-label="教务模块">
        <button v-for="item in tabs" :key="item.key" :disabled="busy" :aria-pressed="tab === item.key"
          @click="tab = item.key">{{ item.label }}</button>
      </nav>
      <p v-if="!tabs.length">当前管理账号暂无模块权限。</p>
      <AdminIdentity v-if="tab === 'identity' && canReadUsers" :request="request" :can-write="canWriteUsers" />
      <CatalogImportPanel v-else-if="tab === 'import' && academicWrite" :request="request" />
      <AcademicExtras v-else-if="(tab === 'notices' && academicWrite) || (tab === 'statistics' && academicRead)"
        :key="tab" :mode="tab" :request="request" :download-csv="downloadCsv" />
      <AcademicWorkflows v-else-if="academicWrite && (tab === 'curriculum' || tab === 'teaching' || tab === 'schedule')"
        :key="tab" :mode="tab" :request="request" />
      <template v-else-if="academicWrite">
      <nav aria-label="教务数据分类" class="academic-actions">
        <button
          v-for="item in resources" :key="item.key" type="button"
          :aria-pressed="selected === item.key" :disabled="busy" @click="openResource(item.key)"
        >{{ item.label }}</button>
      </nav>

      <div class="academic-toolbar">
        <form class="academic-actions" @submit.prevent="run(() => load(1, filter.trim()))">
          <label class="academic-search">编号<input v-model="filter" placeholder="精确查询" maxlength="40" /></label>
          <button type="submit" :disabled="busy">查询</button>
        </form>
        <button type="button" :disabled="busy" @click="openForm(null)">新增{{ resource.label }}</button>
      </div>

      <form v-if="form" class="academic-fields" @submit.prevent="save">
        <label>编号
          <input v-model="form.code" :readonly="!!editing" required pattern="[A-Z0-9][A-Z0-9._\-]{0,39}" maxlength="40" />
        </label>
        <label>名称<input v-model="form.name" required maxlength="100" /></label>
        <label v-if="resource.parent">{{ resource.parent }} ID
          <input v-model.trim="parentIdInput" inputmode="numeric" required />
        </label>
        <label v-if="selected === 'class-groups'">入学年份
          <input v-model.number="form.gradeYear" type="number" min="1900" max="9999" step="1" required />
        </label>
        <template v-if="selected === 'terms'">
          <label>开始日期<input v-model="form.startsOn" type="date" min="1000-01-01" max="9999-12-31" required /></label>
          <label>结束日期<input v-model="form.endsOn" type="date" min="1000-01-01" max="9999-12-31" required /></label>
        </template>
        <label class="academic-check"><input v-model="form.active" type="checkbox" />启用</label>
        <button type="submit" :disabled="busy">保存</button>
        <button type="button" :disabled="busy" @click="form = null; editing = null">取消</button>
      </form>

      <div class="academic-table" role="region" :aria-label="resource.label + '数据表'" tabindex="0">
        <table>
          <caption>{{ resource.label }}数据</caption>
          <thead>
            <tr>
              <th scope="col">ID</th><th scope="col">编号</th><th scope="col">名称</th>
              <th v-if="resource.parent" scope="col">{{ resource.parent }} ID</th>
              <th v-if="selected === 'class-groups'" scope="col">入学年份</th>
              <th v-if="selected === 'terms'" scope="col">起止日期</th>
              <th scope="col">状态</th><th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in page.items"  :key="String(row.id)">
              <td>{{ row.id }}</td><td>{{ row.code }}</td><td>{{ row.name }}</td>
              <td v-if="resource.parent">{{ row.parentId }}</td>
              <td v-if="selected === 'class-groups'">{{ row.gradeYear }}</td>
              <td v-if="selected === 'terms'">{{ row.startsOn }} 至 {{ row.endsOn }}</td>
              <td>{{ row.active ? "启用" : "停用" }}</td>
              <td><button type="button" :aria-label="'编辑 ' + row.name" :disabled="busy" @click="openForm(row)">编辑</button></td>
            </tr>
          </tbody>
        </table>
      </div>

      <p v-if="!busy && !error && !page.items.length">没有匹配的记录。</p>
      <div class="academic-actions" aria-label="分页">
        <button type="button" :disabled="busy || page.page === 1" @click="run(() => load(page.page - 1))">上一页</button>
        <span>第 {{ page.page }} 页，共 {{ page.total }} 条</span>
        <button type="button" :disabled="busy || page.page * page.size >= page.total" @click="run(() => load(page.page + 1))">下一页</button>
      </div>
      </template>
    </template>

    <p v-if="busy" role="status">正在处理…</p>
    <p v-if="status" role="status">{{ status }}</p>
    <p v-if="error" class="academic-error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.academic-panel {
  margin: 24px 0;
  padding: 24px;
  border: 1px solid #d4dbe0;
  border-radius: 6px;
  background: #fff;
}
.academic-panel > * + * { margin-top: 16px; }
.academic-toolbar, .academic-actions, .academic-fields, .academic-search, .academic-check {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.academic-toolbar { justify-content: space-between; }
.academic-toolbar h2 { margin: 0; }
.academic-fields { align-items: end; padding: 12px 0; }
.academic-fields label { display: grid; gap: 4px; }
.academic-fields label.academic-check { display: flex; align-self: center; }
input:not([type="checkbox"]), button {
  min-height: 36px;
  max-width: 100%;
  padding: 5px 10px;
  border: 1px solid #a2aeb8;
  border-radius: 4px;
  color: inherit;
  background: #fff;
  font: inherit;
}
button { cursor: pointer; }
button[aria-pressed="true"], button[type="submit"] {
  color: #fff;
  background: #2c3a46;
  border-color: #2c3a46;
}
button:disabled { opacity: 0.55; cursor: default; }
.academic-table { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; text-align: left; }
caption { text-align: left; padding: 8px; font-weight: 600; }
th, td { padding: 8px; border-bottom: 1px solid #e3e8ec; white-space: nowrap; }
.academic-error { color: #8b1e3f; }
</style>
