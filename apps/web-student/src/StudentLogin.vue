<script setup lang="ts">
import { ref } from "vue";
import { useRouter } from "vue-router";
import { errorMessage } from "./api";
import { useSession } from "./session";

const session = useSession();
const router = useRouter();
const username = ref("");
const password = ref("");
const error = ref("");
const busy = ref(false);
async function login() {
  if (busy.value) return;
  busy.value = true;
  error.value = "";
  try {
    await session.login(username.value.trim(), password.value);
    await router.replace("/");
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    password.value = "";
    busy.value = false;
  }
}
</script>

<template>
  <section class="panel">
    <h2>登录</h2>
    <form @submit.prevent="login">
      <label>账号<input v-model.trim="username" required maxlength="64" autocomplete="username" :disabled="busy"></label>
      <label>密码<input v-model="password" required type="password" maxlength="128" autocomplete="current-password" :disabled="busy"></label>
      <button :disabled="busy">{{ busy ? "登录中…" : "登录" }}</button>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
  </section>
</template>
