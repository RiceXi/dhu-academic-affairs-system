<script setup lang="ts">
import { ref, watch } from "vue";
import { RouterLink, RouterView, useRouter } from "vue-router";
import { useSession } from "./session";
import { errorMessage } from "./api";

const session = useSession();
const router = useRouter();
const error = ref("");
watch(() => session.user, user => {
  if (!user) void router.replace("/login");
});
async function logout() {
  error.value = "";
  try { await session.logout(); } catch (failure) { error.value = errorMessage(failure); }
}
</script>

<template>
  <main class="app-shell">
    <header class="topbar">
      <div><p class="eyebrow">东华大学 · 学生平台</p><h1>教务选课</h1></div>
      <div v-if="session.user" class="account"><span>{{ session.user.displayName || session.user.username }}</span><button @click="logout">退出登录</button></div>
    </header>
    <nav v-if="session.user" class="actions" aria-label="学生端导航">
      <RouterLink to="/">首页</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT', 'enrollment:read')" to="/catalog">开课查询</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT')" to="/curriculum">培养方案</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT')" to="/first-round">第一次志愿</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT')" to="/realtime">实时选课</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT') || session.has('ROLE_TEACHER')" to="/timetable">周课表</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT') || session.has('ROLE_TEACHER')" to="/notices">教务公告</RouterLink>
      <RouterLink v-if="session.has('ROLE_STUDENT', 'enrollment:read')" to="/textbooks">教材意向</RouterLink>
    </nav>
    <p v-if="error" role="alert">{{ error }}</p>
    <RouterView :key="$route.path" />
  </main>
</template>
