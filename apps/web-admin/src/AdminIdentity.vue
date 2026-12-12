<script setup lang="ts">
import { ref, onMounted } from "vue";
import { json } from "./adminApi";
import type { AdminRequest, Id } from "./adminApi";
const props = defineProps<{ request: AdminRequest; canWrite: boolean }>();
const base = "/api/v1/admin/identity";
interface Role { code: string; name: string; permissions: string[] }
interface Account { id: Id; username: string; displayName: string; enabled: boolean; roles: Role[] }
const rows = ref<Account[]>([]);
const roles = ref<Role[]>([]);
const editing = ref<Id>();
const username = ref("");
const displayName = ref("");
const password = ref("");
const enabled = ref(true);
const roleCodes = ref<string[]>([]);
const busy = ref(false);
const error = ref("");
const status = ref("");
const loaded = ref(false);
async function run(task: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  status.value = "";
  try { await task(); }
  catch (cause) { error.value = cause instanceof Error ? cause.message : "操作失败。"; }
  finally { busy.value = false; }
}
async function load() {
  [rows.value, roles.value] = await Promise.all([
    props.request<Account[]>(base + "/users"), props.request<Role[]>(base + "/roles")
  ]);
  loaded.value = true;
}
function edit(row?: Account) {
  editing.value = row?.id;
  username.value = row?.username ?? "";
  displayName.value = row?.displayName ?? "";
  enabled.value = row?.enabled ?? true;
  roleCodes.value = row?.roles.map(role => role.code) ?? [];
  password.value = "";
}
function save() {
  return run(async () => {
    if (!props.canWrite || !roleCodes.value.length) throw new Error("请选择至少一个角色。");
    const fields = { displayName: displayName.value, enabled: enabled.value, roleCodes: roleCodes.value };
    try {
      const account = editing.value === undefined
        ? await props.request<Account>(base + "/users", json("POST", { ...fields, username: username.value, password: password.value }))
        : await props.request<Account>(base + "/users/" + editing.value, json("PATCH", fields));
      edit(account);
      status.value = "账号已保存。";
      await load();
    } finally { password.value = ""; }
  });
}
function resetPassword() {
  return run(async () => {
    if (!props.canWrite || editing.value === undefined || new TextEncoder().encode(password.value).length > 72 ||
      password.value.length < 12) throw new Error("密码至少 12 个字符且不超过 72 个 UTF-8 字节。");
    try {
      await props.request(base + "/users/" + editing.value + "/password", json("PUT", { password: password.value }));
      status.value = "密码已重置。";
    } finally { password.value = ""; }
  });
}
onMounted(() => void run(load));
</script>

<template>
  <section class="admin-workflow" aria-label="用户和角色">
    <h3>用户和角色</h3>
    <button :disabled="busy" @click="run(load)">刷新用户</button>
    <p v-if="loaded && !rows.length">暂无用户。</p>
    <ul>
      <li v-for="row in rows" :key="String(row.id)">
        <button :disabled="busy || !canWrite" @click="edit(row)">{{ row.username }}</button>
        {{ row.displayName }} · {{ row.enabled ? "已启用" : "已停用" }} · {{ row.roles.map(role => role.name).join("、") }}
      </li>
    </ul>
    <details><summary>角色权限清单</summary>
      <ul><li v-for="role in roles" :key="role.code">{{ role.name }}（{{ role.code }}） · {{ role.permissions.join("、") }}</li></ul>
    </details>
    <p v-if="!canWrite">当前账号可以查看，缺少修改用户的权限。</p>
    <form v-else class="admin-fields" @submit.prevent="save">
      <h4>{{ editing === undefined ? "新增用户" : "编辑用户" }}</h4>
      <button v-if="editing !== undefined" type="button" :disabled="busy" @click="edit()">新增用户</button>
      <label>用户名<input v-model.trim="username" required pattern="[a-z0-9._\-]{3,64}" :readonly="editing !== undefined" :disabled="busy"></label>
      <label>显示名称<input v-model.trim="displayName" required maxlength="100" :disabled="busy"></label>
      <label>密码<input v-model="password" type="password" :required="editing === undefined" minlength="12" maxlength="128" autocomplete="new-password" :disabled="busy"></label>
      <label><input v-model="enabled" type="checkbox" :disabled="busy">启用账号</label>
      <fieldset :disabled="busy"><legend>角色</legend>
        <label v-for="role in roles" :key="role.code"><input v-model="roleCodes" type="checkbox" :value="role.code">{{ role.name }}</label>
      </fieldset>
      <div class="academic-actions">
        <button :disabled="busy || !roleCodes.length">保存用户</button>
        <button v-if="editing !== undefined" type="button" :disabled="busy || !password" @click="resetPassword">重置密码</button>
      </div>
    </form>
    <p v-if="busy" role="status">处理中…</p><p v-if="error" role="alert">{{ error }}</p><p v-if="status" role="status">{{ status }}</p>
  </section>
</template>
