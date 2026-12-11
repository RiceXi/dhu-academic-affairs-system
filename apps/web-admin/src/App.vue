<script setup lang="ts">
import AcademicPanel from "./AcademicPanel.vue";
</script>

<template>
  <main class="admin-shell">
    <aside class="sidebar">
      <p class="brand">东华大学 · 教务</p>
      <nav aria-label="导航"><a href="#academic" class="active">教务管理</a><a href="/swagger-ui.html">接口文档</a></nav>
    </aside>
    <section class="content">
      <header class="page-header"><h1>教务控制台</h1></header>
      <AcademicPanel />
    </section>
  </main>
</template>
