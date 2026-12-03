<script setup lang="ts">
import { ref, watch } from "vue";
import { ElButton } from "element-plus";
import "element-plus/theme-chalk/el-button.css";
import { ApiError, signIn, signOut, submitIntent, validId } from "./firstRound";
import type { Receipt, Session } from "./firstRound";

const session = ref<Session | null>(null);
const username = ref("");
const password = ref("");
const roundId = ref("");
const teachingClassId = ref("");
const busy = ref(false);
const message = ref("");
const traceId = ref("");
const receipt = ref<Receipt | null>(null);
const retry = ref(false);

function clearFeedback() {
  message.value = "";
  traceId.value = "";
  receipt.value = null;
  retry.value = false;
}

watch([roundId, teachingClassId], clearFeedback, { flush: "sync" });

function showError(error: unknown) {
  message.value = error instanceof Error ? error.message : "请求失败，请重试。";
  traceId.value = error instanceof ApiError ? error.traceId : "";
}

async function login() {
  if (busy.value || session.value) return;
  clearFeedback();
  busy.value = true;
  try {
    session.value = await signIn(username.value.trim(), password.value);
  } catch (error) {
    showError(error);
  } finally {
    password.value = "";
    busy.value = false;
  }
}

function clearSession() {
  session.value = null;
  username.value = "";
  password.value = "";
  roundId.value = "";
  teachingClassId.value = "";
  clearFeedback();
}

async function logout() {
  if (busy.value || !session.value) return;
  const token = session.value.refreshToken;
  clearSession();
  busy.value = true;
  try {
    await signOut(token);
  } catch {
    message.value = "本地会话已退出，服务端未确认注销。";
  } finally {
    busy.value = false;
  }
}

async function submit() {
  if (busy.value || !session.value?.canSubmit || receipt.value) return;
  clearFeedback();
  if (!validId(roundId.value) || !validId(teachingClassId.value)) {
    message.value = "轮次和教学班编号须为 1 至 9223372036854775807 的整数。";
    return;
  }
  busy.value = true;
  try {
    receipt.value = await submitIntent(session.value.accessToken, roundId.value, teachingClassId.value);
  } catch (error) {
    if (error instanceof ApiError && (error.status === 401 || error.code === "AUTH_401")) {
      clearSession();
      showError(error);
      message.value = "登录已失效，请重新登录。";
    } else {
      showError(error);
      if (error instanceof ApiError) {
        if (error.status === 403 || error.code === "AUTH_403") session.value.canSubmit = false;
        retry.value = error.status === 0 || error.status >= 500 || error.status === 200;
      }
    }
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="app-shell">
    <header class="topbar">
      <div><p class="eyebrow">东华大学 · 学生平台</p><h1>第一次选课志愿</h1></div>
      <div v-if="session" class="account">
        <span>{{ session.username }}</span>
        <el-button :disabled="busy" @click="logout">退出登录</el-button>
      </div>
    </header>
    <section v-if="!session" class="panel">
      <h2>学生登录</h2>
      <form @submit.prevent="login">
        <label>账号<input v-model="username" required maxlength="64" autocomplete="username" :disabled="busy"></label>
        <label>密码<input v-model="password" required maxlength="128" type="password" autocomplete="current-password" :disabled="busy"></label>
        <el-button type="primary" native-type="submit" :loading="busy">登录</el-button>
      </form>
    </section>
    <section v-else-if="session.canSubmit" class="panel">
      <h2>提交志愿</h2>
      <p>填写本轮公布的编号。提交后等待统一录取，提交先后不影响结果。</p>
      <form @submit.prevent="submit">
        <label>轮次编号<input v-model.trim="roundId" inputmode="numeric" required :disabled="busy"></label>
        <label>教学班编号<input v-model.trim="teachingClassId" inputmode="numeric" required :disabled="busy"></label>
        <el-button type="primary" native-type="submit" :loading="busy" :disabled="!!receipt">
          {{ receipt ? "已提交" : retry ? "重试原志愿" : "提交志愿" }}
        </el-button>
      </form>
    </section>
    <section v-else class="panel"><h2>暂无提交权限</h2><p>请使用具有选课权限的学生账号登录。</p></section>
    <div aria-live="polite" aria-atomic="true">
      <section v-if="receipt" class="panel success">
        <h2>志愿已提交，等待结果发布</h2>
        <dl>
          <dt>轮次编号</dt><dd>{{ receipt.roundId }}</dd>
          <dt>教学班编号</dt><dd>{{ receipt.teachingClassId }}</dd>
          <dt>规则版本</dt><dd>{{ receipt.ruleVersion }}</dd>
          <dt>首次受理时间</dt><dd><time :datetime="receipt.submittedAt">{{ new Date(receipt.submittedAt).toLocaleString() }}</time></dd>
          <dt>请求追踪号</dt><dd>{{ receipt.traceId }}</dd>
        </dl>
      </section>
      <div v-if="message" class="notice"><strong>{{ message }}</strong><p v-if="traceId">请求追踪号 {{ traceId }}</p></div>
    </div>
  </main>
</template>
