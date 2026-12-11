import { createApp, h } from "vue";
import { createPinia } from "pinia";
import { createRouter, createWebHistory } from "vue-router";
import App from "./App.vue";
import StudentLogin from "./StudentLogin.vue";
import StudentRead from "./StudentRead.vue";
import EnrollmentPage from "./EnrollmentPage.vue";
import { useSession } from "./session";
import "./styles.css";

const pinia = createPinia();
const session = useSession(pinia);
const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    { path: "/login", component: StudentLogin },
    { path: "/", component: { render: () => h("section", { class: "panel" }, [
      h("h2", "教务服务"),
      h("p", "可查看培养方案、办理选退课及查询周课表。"),
      h("p", "学期、轮次与教学班编号目前按教务通知填写。学生目录和轮次查询接口尚未开放。")
    ]) } },
    { path: "/curriculum", component: StudentRead, props: { kind: "curriculum" }, meta: { student: true } },
    { path: "/first-round", component: EnrollmentPage, props: { mode: "first" }, meta: { student: true } },
    { path: "/realtime", component: EnrollmentPage, props: { mode: "realtime" }, meta: { student: true } },
    { path: "/timetable", component: StudentRead, props: { kind: "timetable" }, meta: { timetable: true } },
    { path: "/forbidden", component: { render: () => h("section", { class: "panel" }, [
      h("h2", "无权限"), h("p", "当前账号无法访问此页面。")
    ]) } },
    { path: "/:pathMatch(.*)*", redirect: "/" }
  ]
});
router.beforeEach(to => {
  if (to.path === "/login") return session.user ? "/" : true;
  if (!session.user) return "/login";
  if (to.meta.student && !session.has("ROLE_STUDENT")) return "/forbidden";
  if (to.meta.timetable && !session.has("ROLE_STUDENT") && !session.has("ROLE_TEACHER")) return "/forbidden";
  return true;
});
createApp(App).use(pinia).use(router).mount("#app");
