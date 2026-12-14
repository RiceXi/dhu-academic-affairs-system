import { test, expect } from "@playwright/test";
import { createHash, randomBytes } from "node:crypto";
import { loadEnvFile } from "node:process";

loadEnvFile(process.env.COMPOSE_ENV_FILE || ".env.full-stack.example");

async function login(page, type, credentials) {
  const admin = type === "ADMIN";
  await page.goto(admin ? "/admin/" : "/");
  await page.getByLabel(admin ? "管理员账号" : "账号", { exact: true }).fill(credentials?.username ?? process.env[`DEMO_${type}_USERNAME`]);
  await page.getByLabel("密码", { exact: true }).fill(credentials?.password ?? process.env[`DEMO_${type}_PASSWORD`]);
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

async function adminHeaders(request) {
  const response = await request.post("/api/v1/auth/login", {
    data: { username: process.env.DEMO_ADMIN_USERNAME, password: process.env.DEMO_ADMIN_PASSWORD }
  });
  expect(response.ok()).toBe(true);
  return { Authorization: "Bearer " + (await response.json()).data.accessToken };
}

test("edits demo prerequisites and a teaching class, then checks and publishes a schedule", async ({ page }, testInfo) => {
  await login(page, "ADMIN");
  const terms = page.getByRole("region", { name: "学期数据表" });
  await expect(terms.getByRole("row").filter({ hasText: "DEMO-2027-SPRING" })).toBeVisible();
  await page.getByPlaceholder("精确查询").fill("DEMO-NOT-FOUND");
  await page.getByRole("button", { name: "查询", exact: true }).click();
  await expect(page.getByText("没有匹配的记录。")).toBeVisible();
  await page.getByRole("button", { name: "培养方案与先修" }).click();
  await page.getByLabel("专业代码").fill("DEMO-SE");
  await page.getByLabel("入学年份").fill("2026");
  await page.getByRole("button", { name: "查询版本" }).click();
  await expect(page.getByText(/DEMO-V1 · PUBLISHED/)).toBeVisible();

  const planDraft = {
    gradeYear: 2026, majorCode: "DEMO-SE", planVersion: "DEMO-E2E-V2",
    courses: [
      { courseCode: "DEMO-SE-FOUNDATIONS", courseName: "Software Engineering Foundations", credits: 2, suggestedTerm: "1A" },
      { courseCode: "DEMO-SE-PRACTICE", courseName: "Enterprise Java Practice", credits: 3, suggestedTerm: "1B" }
    ]
  };
  const contentHash = createHash("sha256").update(JSON.stringify(planDraft)).digest("hex");
  const source = {
    sourceId: "manual-csv", sourceUrl: `urn:dhu:manual-csv:${contentHash}`,
    contentHash, fetchedAt: "2026-12-08T00:00:00Z", parserVersion: "demo-playwright-1", rawFileId: "demo/e2e-plan.json"
  };
  await page.getByLabel("培养方案草稿 JSON").fill(JSON.stringify({ ...planDraft, source }));
  await page.getByRole("button", { name: "预览草稿" }).click();
  await expect(page.getByRole("button", { name: "登记草稿" })).toBeEnabled();
  await page.getByRole("button", { name: "登记草稿" }).click();
  await expect(page.getByText(/草稿已登记/)).toBeVisible();
  await page.getByRole("button", { name: "查询版本" }).click();
  await page.getByRole("listitem").filter({ hasText: "DEMO-E2E-V2 · DRAFT" })
    .getByRole("button", { name: "发布此版本" }).click();
  await expect(page.getByText(/DEMO-E2E-V2 · PUBLISHED/)).toBeVisible();

  await page.getByLabel("课程代码", { exact: true }).fill("DEMO-SE-PRACTICE");
  await page.getByRole("button", { name: "查询先修" }).click();
  await expect(page.getByLabel(/先修课代码/)).toHaveValue("DEMO-SE-FOUNDATIONS");
  await page.getByLabel(/先修课代码/).fill("");
  await page.getByRole("button", { name: "保存先修配置" }).click();
  await expect(page.getByText("先修规则已保存。")).toBeVisible();
  await page.getByLabel(/先修课代码/).fill("DEMO-SE-FOUNDATIONS");
  await page.getByRole("button", { name: "保存先修配置" }).click();
  await expect(page.getByText("先修规则已保存。")).toBeVisible();
  await page.getByRole("button", { name: "教学任务", exact: true }).click();
  await page.getByLabel("学期代码").fill("DEMO-2027-SPRING");
  await page.getByRole("button", { name: "查询教学任务" }).click();
  await page.getByRole("button", { name: /DEMO-SE-PRACTICE/ }).click();
  const openClass = page.getByRole("listitem").filter({ hasText: "容量 10" });
  await openClass.getByRole("button", { name: /编辑教学班/ }).click();
  await page.getByLabel("容量", { exact: true }).fill("11");
  await page.getByRole("button", { name: "保存教学班" }).click();
  await expect(page.getByText("教学班已保存。")).toBeVisible();
  const changedClass = page.getByRole("listitem").filter({ hasText: "容量 11" });
  await expect(changedClass).toBeVisible();
  await changedClass.getByRole("button", { name: /编辑教学班/ }).click();
  await page.getByLabel("容量", { exact: true }).fill("10");
  await page.getByRole("button", { name: "保存教学班" }).click();
  await expect(openClass).toBeVisible();
  await page.getByRole("button", { name: "排课发布" }).click();
  await page.getByLabel("学期代码").fill("DEMO-2027-SPRING");
  await page.getByRole("button", { name: "读取排课草稿" }).click();
  const schedule = page.getByLabel("排课计划 JSON");
  const plan = JSON.parse(await schedule.inputValue());
  plan.rooms[0].capacity += 1;
  await schedule.fill(JSON.stringify(plan, null, 2));
  await page.getByRole("button", { name: "保存排课草稿" }).click();
  await expect(page.getByText("排课草稿已保存。")).toBeVisible();
  await page.getByRole("button", { name: "检查已保存草稿" }).click();
  await expect(page.getByText("此版本未发现排课冲突。")).toBeVisible();
  await page.getByRole("button", { name: "发布已保存草稿" }).click();
  await expect(page.getByText(/已发布课表版本/)).toBeVisible();
  await page.getByRole("button", { name: "查询周课表" }).click();
  const publishedClasses = page.getByRole("region", { name: "教务周课表" })
    .getByRole("listitem").filter({ hasText: "DEMO-ROOM-A" });
  await expect(publishedClasses).toHaveCount(2);
  if (process.env.E2E_CAPTURE === "1") {
    await page.screenshot({ path: testInfo.outputPath("admin-published-week.png"), fullPage: true, animations: "disabled" });
  }
  for (const width of [390, 1440]) {
    await page.setViewportSize({ width, height: 850 });
    expect(await page.locator("body").evaluate(body => body.scrollWidth <= body.clientWidth)).toBe(true);
  }
  const week = page.getByRole("region", { name: "教务周课表" });
  await week.getByLabel("课程代码（选填）").fill("DEMO-NOT-FOUND");
  await week.getByRole("button", { name: "查询周课表" }).click();
  await expect(week.getByText("本周没有符合条件的课程安排。")).toBeVisible();
  await page.getByLabel("学期代码").fill("DEMO-NOT-FOUND");
  await week.getByRole("button", { name: "查询周课表" }).click();
  await expect(week.getByRole("alert")).toHaveText("该学期暂无已发布课表。");
});


async function chooseSection(page, selectionNo) {
  await page.getByRole("link", { name: "开课查询" }).click();
  await page.getByRole("combobox", { name: /学期/ }).selectOption("DEMO-2027-SPRING");
  await page.getByLabel("课程名称或编号").fill("DEMO-SE-PRACTICE");
  await page.getByRole("button", { name: "查询开课" }).click();
  await page.getByRole("button", { name: "Enterprise Java Practice" }).click();
  await page.getByRole("listitem").filter({ hasText: selectionNo })
    .getByRole("link", { name: "前往实时选课" }).click();
  await page.getByLabel("已配置轮次").selectOption("1");
  await expect(page.getByLabel("轮次编号")).toHaveValue("1");
}

async function awaitConfirmation(page) {
  const status = page.getByRole("button", { name: "查询请求状态" });
  await expect(page.getByLabel("请求编号")).not.toHaveValue("");
  await expect(async () => {
    await status.click();
    await expect(page.getByText("已确认（CONFIRMED）")).toBeVisible({ timeout: 700 });
  }).toPass({ timeout: 15_000, intervals: [600, 1200, 2000] });
}

async function readTimetable(page) {
  await page.getByRole("link", { name: "周课表" }).click();
  await page.getByLabel("学期代码").fill("DEMO-2027-SPRING");
  await page.getByRole("button", { name: "查询", exact: true }).click();
}

test("uses the live catalog, waitlist, registration, withdrawal and timetable as a student", async ({ page }, testInfo) => {
  await login(page, "STUDENT");
  await page.getByRole("link", { name: "培养方案" }).click();
  await expect(page.getByText("已发布版本 DEMO-E2E-V2")).toBeVisible();
  await chooseSection(page, "000002");
  await page.getByRole("button", { name: "实时选课", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText(/满|名额/);
  await page.getByRole("button", { name: "加入候补", exact: true }).click();
  await awaitConfirmation(page);
  await page.getByRole("button", { name: "查询候补状态" }).click();
  await expect(page.getByText("当前已加入候补。")).toBeVisible();
  await page.getByRole("button", { name: "取消候补", exact: true }).click();
  await awaitConfirmation(page);
  await page.getByRole("button", { name: "查询候补状态" }).click();
  await expect(page.getByText("当前未加入候补。")).toBeVisible();

  await chooseSection(page, "000001");
  const enrollment = page.getByLabel("选课记录编号");
  await page.getByRole("button", { name: "实时选课", exact: true }).click();
  await awaitConfirmation(page);
  await expect(enrollment).not.toHaveValue("");
  const enrollmentId = await enrollment.inputValue();
  await readTimetable(page);
  await expect(page.getByText("Enterprise Java Practice", { exact: true })).toBeVisible();
  if (process.env.E2E_CAPTURE === "1") {
    await page.setViewportSize({ width: 390, height: 844 });
    await page.screenshot({ path: testInfo.outputPath("student-confirmed-week.png"), fullPage: true, animations: "disabled" });
    await page.setViewportSize({ width: 1280, height: 720 });
  }

  await chooseSection(page, "000001");
  await enrollment.fill(enrollmentId);
  await page.getByRole("button", { name: "退课", exact: true }).click();
  await awaitConfirmation(page);
  await readTimetable(page);
  await expect(page.getByText(/发布版/)).toBeVisible();
  await expect(page.getByText("Enterprise Java Practice", { exact: true })).toHaveCount(0);
});

test("submits a first-round intent and checks the result before and after publication", async ({ page, request }) => {
  test.setTimeout(105_000);
  const roundId = process.env.E2E_FIRST_ROUND_ID;
  const classId = process.env.E2E_FIRST_ROUND_CLASS_ID;
  test.skip(!roundId || !classId, "Supply an open first-round window and an eligible synthetic section.");
  await login(page, "STUDENT");
  await page.getByRole("link", { name: /第一次/ }).click();
  await page.getByLabel("已配置轮次").selectOption(roundId);
  await expect(page.getByLabel("轮次编号")).toHaveValue(roundId);
  await page.getByLabel("教学班编号").fill(classId);
  await page.getByRole("button", { name: "提交志愿" }).click();
  await expect(page.getByText("志愿已提交，等待结果发布")).toBeVisible();
  await page.getByRole("button", { name: "查询录取结果" }).click();
  await expect(page.getByText("录取结果尚未发布。")).toBeVisible();

  const headers = await adminHeaders(request);
  const batch = "/api/v1/admin/enrollment/first-rounds/" + roundId;
  // Wait for the real test round to close and freeze before drawing.
  await expect.poll(async () => {
    const response = await request.post(batch + "/draw", { headers });
    return response.status();
  }, { timeout: 65_000, intervals: [1000, 2000, 3000] }).toBe(200);
  const published = await request.post(batch + "/publish", { headers });
  expect(published.ok()).toBe(true);
  expect((await published.json()).data.state).toBe("PUBLISHED");

  await page.getByRole("button", { name: "查询录取结果" }).click();
  await expect(page.getByText(/教学班.*已录取/)).toBeVisible();
  await expect(page.getByText("志愿已提交，等待结果发布")).toHaveCount(0);
  await page.getByLabel("已配置轮次").selectOption("");
  await expect(page.getByText(/教学班.*已录取/)).toHaveCount(0);
});

test("creates a teacher through the admin UI and reads the teacher timetable", async ({ page, request }) => {
  const teacher = { username: "demo-teacher-timetable", password: randomBytes(24).toString("hex") };
  await login(page, "ADMIN");
  await page.getByRole("button", { name: "用户和角色" }).click();
  const identity = page.getByRole("region", { name: "用户和角色" });
  await identity.getByLabel("用户名").fill(teacher.username);
  await identity.getByLabel("显示名称").fill("合成课表教师");
  await identity.getByLabel("密码", { exact: true }).fill(teacher.password);
  await identity.getByRole("checkbox", { name: "教师", exact: true }).check();
  await identity.getByRole("button", { name: "保存用户" }).click();
  await expect(identity.getByText("账号已保存。")).toBeVisible();

  const headers = await adminHeaders(request);
  const binding = await request.put("/api/v1/admin/schedule/accounts/" + teacher.username, {
    headers, data: { kind: "TEACHER", code: "DEMO-TEACHER-001" }
  });
  expect(binding.ok()).toBe(true);

  await login(page, "TEACHER", teacher);
  await readTimetable(page);
  await expect(page.getByRole("heading", { name: "教师课表" })).toBeVisible();
  await expect(page.getByText("Enterprise Java Practice", { exact: true })).toHaveCount(2);
  await page.getByRole("button", { name: "下一周" }).click();
  await expect(page.getByText(/第 2 周.*发布版/)).toBeVisible();
  await expect(page.getByText("Enterprise Java Practice", { exact: true })).toHaveCount(2);
  const adjustments = page.getByRole("region", { name: "本周课表调整" });
  await expect(adjustments).toHaveCount(0);

  const termCode = "DEMO-2027-SPRING";
  const draftPath = "/api/v1/admin/schedule/" + termCode + "/draft";
  const draftResponse = await request.get(draftPath, { headers });
  expect(draftResponse.ok()).toBe(true);
  const { revision, plan } = (await draftResponse.json()).data;
  const meeting = plan.classes[0].meetings[0];
  const originalRoom = plan.rooms.find(room => room.code === meeting.roomCode);
  plan.rooms.push({ ...originalRoom, code: "DEMO-ROOM-RESCHEDULED" });
  meeting.roomCode = "DEMO-ROOM-RESCHEDULED";
  const saved = await request.put(draftPath, { headers, data: { baseRevision: revision, plan } });
  expect(saved.ok()).toBe(true);
  const changed = (await saved.json()).data;
  const published = await request.post("/api/v1/admin/schedule/publish", {
    headers, data: { termCode, revision: changed.revision }
  });
  expect(published.ok()).toBe(true);

  await page.getByRole("button", { name: "查询", exact: true }).click();
  await expect(adjustments.getByRole("heading", { name: "调整后的安排" })).toBeVisible();
  await expect(adjustments.getByRole("heading", { name: "上一版本的原安排" })).toBeVisible();
  await expect(adjustments.getByRole("listitem")).toHaveCount(2);
  await expect(adjustments.getByRole("listitem").first()).toContainText("DEMO-ROOM-RESCHEDULED");
  await expect(adjustments.getByRole("listitem").last()).toContainText(originalRoom.code);
  await page.setViewportSize({ width: 390, height: 844 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
});

function catalogBody(courses) {
  const contentHash = createHash("sha256").update(JSON.stringify(courses)).digest("hex");
  return JSON.stringify({
    termCode: "DEMO-2027-SPRING",
    source: {
      sourceId: "manual-csv", sourceUrl: `urn:dhu:manual-csv:${contentHash}`, contentHash,
      fetchedAt: "2026-12-08T00:00:00Z", parserVersion: "demo-browser-catalog", rawFileId: "demo/catalog.json"
    },
    courses
  });
}

test("previews, rolls back and retains course imports against the live API", async ({ page }) => {
  await login(page, "ADMIN");
  await page.getByRole("button", { name: "导入控制台" }).click();
  const console = page.getByRole("region", { name: "导入控制台" });
  const course = { courseCode: "DEMO-CATALOG-001", courseName: "合成目录课程", credits: 2, department: "演示学院" };
  const content = console.getByLabel("目录 JSON");
  const preview = console.getByRole("button", { name: "预览差异" });
  const save = console.getByRole("button", { name: "保存批次" });
  const confirm = console.getByRole("checkbox", { name: "已核对差异" });

  await content.fill(catalogBody([course, { ...course, sourceLocation: { table: 1, row: 2 } }]));
  await preview.click();
  await expect(console.getByRole("list", { name: "错误清单" })).toContainText("DUPLICATE_COURSE_CODE");
  await expect(save).toBeDisabled();

  await content.fill(catalogBody([course]));
  await preview.click();
  await expect(console.getByText(/新增 1 · 修改 0/)).toBeVisible();
  await confirm.check();
  await save.click();
  const firstResult = console.getByRole("status").filter({ hasText: "已保存批次" });
  await expect(firstResult).toBeVisible();
  const batchId = (await firstResult.textContent()).match(/已保存批次 (\d+)/)[1];
  await firstResult.getByRole("button", { name: "查看结果" }).click();
  await expect(console.getByRole("heading", { name: new RegExp(`批次 ${batchId} .*当前批次`) })).toBeVisible();
  await console.getByText("来源与版本", { exact: true }).click();
  await expect(console.getByText("demo-browser-catalog", { exact: true })).toBeVisible();

  await console.getByLabel(/基线批次编号/).fill(batchId);
  await content.fill(catalogBody([{ ...course, credits: 3 }]));
  await preview.click();
  await expect(console.getByText(/新增 0 · 修改 1/)).toBeVisible();
  await confirm.check();
  await save.click();
  await expect(console.getByRole("status").filter({ hasText: "已保存批次" })).toBeVisible();
  await console.getByRole("button", { name: "查看结果" }).click();
  await expect(console.getByRole("listitem").filter({ hasText: "DEMO-CATALOG-001" })).toContainText("3 学分");
  const revised = console.getByRole("heading", { name: /^批次 .*当前批次$/ });
  const revisedId = (await revised.textContent()).match(/批次 (\d+)/)[1];
  expect(revisedId).not.toBe(batchId);

  const rollback = console.getByRole("button", { name: "回滚批次", exact: true });
  await rollback.click();
  const confirmation = console.getByRole("group", { name: "确认回滚批次" });
  await confirmation.getByRole("button", { name: "取消", exact: true }).click();
  await expect(revised).toBeVisible();
  await rollback.click();
  await confirmation.getByRole("button", { name: "确认回滚", exact: true }).click();
  const feedback = console.getByRole("status").filter({ hasText: `批次 ${revisedId} 已回滚` });
  await expect(feedback).toContainText(`当前批次 ${batchId}`);
  await expect(console.getByRole("heading", { name: new RegExp(`批次 ${revisedId} .*已回滚`) })).toBeVisible();
  await expect(console.getByRole("listitem").filter({ hasText: "DEMO-CATALOG-001" })).toContainText("3 学分");
  await feedback.getByRole("button", { name: "查看当前批次" }).click();
  await expect(console.getByRole("heading", { name: new RegExp(`批次 ${batchId} .*当前批次`) })).toBeVisible();
  await expect(console.getByRole("listitem").filter({ hasText: "DEMO-CATALOG-001" })).toContainText("2 学分");

  await page.setViewportSize({ width: 390, height: 844 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
});
