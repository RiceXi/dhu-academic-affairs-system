<script setup lang="ts">
import { ElButton, ElTag } from "element-plus";
import AcademicPanel from "./AcademicPanel.vue";
import "element-plus/theme-chalk/el-button.css";
import "element-plus/theme-chalk/el-tag.css";

const modules = [
  { name: "身份与权限", state: "已建立后端基础" },
  { name: "教务数据", state: "学期、院系、专业、班级、学生和教师管理" },
  { name: "数据导入", state: "等待导入模块接入" }
];
</script>

<template>
  <main class="admin-shell">
    <aside class="sidebar">
      <p class="brand">DHU · 教务</p>
      <nav aria-label="主导航">
        <a class="active" href="#overview">工作台</a>
        <a href="#identity">身份权限</a>
        <a href="#academic">教务数据</a>
        <a href="#import">数据导入</a>
      </nav>
    </aside>

    <section class="content">
      <header class="page-header">
        <div>
          <p class="eyebrow">管理控制台</p>
          <h1>教务工作台</h1>
        </div>
        <el-tag effect="plain">基础脚手架</el-tag>
      </header>

      <section id="overview" class="module-list" aria-label="模块状态">
        <article v-for="module in modules" :key="module.name">
          <h2>{{ module.name }}</h2>
          <p>{{ module.state }}</p>
        </article>
      </section>

      <AcademicPanel />

      <section class="notice">
        <strong>当前可用能力</strong>
        <p>JWT 登录、RBAC、统一错误响应、Trace ID、审计日志和 OpenAPI 文档。</p>
        <el-button type="primary" tag="a" href="/swagger-ui.html" target="_blank">
          打开接口文档
        </el-button>
      </section>
    </section>
  </main>
</template>
