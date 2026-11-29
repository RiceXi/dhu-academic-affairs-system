<script setup lang="ts">
import { ElButton, ElTag } from "element-plus";
import "element-plus/theme-chalk/el-button.css";
import "element-plus/theme-chalk/el-tag.css";

const serviceItems = [
  { label: "身份认证", value: "基础接口已就绪" },
  { label: "第二次选课", value: "待选课模块接入" },
  { label: "我的课表", value: "待排课模块接入" }
];
</script>

<template>
  <main class="app-shell">
    <header class="topbar">
      <div>
        <p class="eyebrow">东华大学 · 学生平台</p>
        <h1>教务选课系统</h1>
      </div>
      <el-tag type="success" effect="plain">基础脚手架</el-tag>
    </header>

    <section class="status-grid" aria-label="系统状态">
      <article v-for="item in serviceItems" :key="item.label" class="status-item">
        <span>{{ item.label }}</span>
        <strong>{{ item.value }}</strong>
      </article>
    </section>

    <section class="workspace">
      <div>
        <p class="section-label">当前阶段</p>
        <h2>学生端基础设施</h2>
        <p class="description">
          前端工作区、类型检查和构建流程已建立。选课流程将在身份与选课 API 完成后接入。
        </p>
      </div>
      <el-button type="primary" tag="a" href="/swagger-ui.html" target="_blank">
        查看后端接口
      </el-button>
    </section>
  </main>
</template>
