<script setup lang="ts">
import { computed } from "vue";
import { layoutWeek, weekDays } from "./timetable";
import type { Lesson, ScheduleChanges } from "./timetable";

const props = defineProps<{ lessons: Lesson[]; changes?: ScheduleChanges }>();
const days = computed(() => layoutWeek(props.lessons));
const periodCount = computed(() => Math.max(1, ...props.lessons.map(lesson => lesson.lastPeriod)));
const changeGroups = computed(() => [
  { title: "调整后的安排", lessons: props.changes?.added ?? [] },
  { title: "上一版本的原安排", lessons: props.changes?.removed ?? [] },
].filter(group => group.lessons.length));
</script>

<template>
  <section v-if="changeGroups.length" class="schedule-changes" aria-label="本周课表调整">
    <h3>本周课表调整</h3>
    <div v-for="group in changeGroups" :key="group.title">
      <h4>{{ group.title }}</h4>
      <ul>
        <li v-for="(lesson, index) in group.lessons" :key="index">
          {{ lesson.courseName }} · {{ lesson.date }} · 第 {{ lesson.firstPeriod }}–{{ lesson.lastPeriod }} 节 ·
          {{ lesson.startsAt }}–{{ lesson.endsAt }} · {{ lesson.campusCode }} · {{ lesson.roomCode }}
        </li>
      </ul>
    </div>
  </section>
  <p v-if="!lessons.length" role="status">本周没有课程。</p>
  <div v-else class="week-grid">
    <section v-for="(day, index) in days" :key="weekDays[index]" class="day" :aria-label="weekDays[index]">
      <h3>{{ weekDays[index] }}</h3>
      <div class="day-grid" :style="{ '--periods': periodCount, '--lanes': day.lanes }">
        <article v-for="entry in day.entries" :key="entry.key" class="lesson"
          :style="{ gridRow: entry.lesson.firstPeriod + ' / ' + (entry.lesson.lastPeriod + 1), gridColumn: entry.lane }">
          <strong>{{ entry.lesson.courseName }}</strong>
          <span>{{ entry.lesson.date }} · 第 {{ entry.lesson.firstPeriod }}–{{ entry.lesson.lastPeriod }} 节</span>
          <span>{{ entry.lesson.startsAt }}–{{ entry.lesson.endsAt }}</span>
          <span>{{ entry.lesson.campusCode }} · {{ entry.lesson.roomCode }}</span>
          <span v-if="entry.overlaps" class="overlap">时段重叠</span>
        </article>
        <p v-if="!day.entries.length" class="free">无课</p>
      </div>
    </section>
  </div>
</template>

<style scoped>
.schedule-changes { overflow-wrap: anywhere; margin-block-end: 1rem; }
.schedule-changes li { margin-block: .25rem; }
.week-grid { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: .5rem; }
.day { min-width: 0; }
.day h3 { text-align: center; }
.day-grid {
  display: grid;
  grid-template-rows: repeat(var(--periods), minmax(6.5rem, auto));
  grid-template-columns: repeat(var(--lanes), minmax(0, 1fr));
  gap: 4px;
  background: #edf1f4;
}
.lesson { display: grid; align-content: start; gap: .25rem; min-width: 0; overflow-wrap: anywhere; padding: .45rem; border: 1px solid #aab6c4; background: #fff; font-size: .85rem; }
.overlap { font-weight: 700; }
.free { margin: .5rem; color: #52616c; }
@media (max-width: 1050px) {
  .week-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .day-grid { display: flex; flex-direction: column; }
}
@media (max-width: 560px) {
  .week-grid { grid-template-columns: minmax(0, 1fr); }
  .day h3 { text-align: left; }
}
</style>
