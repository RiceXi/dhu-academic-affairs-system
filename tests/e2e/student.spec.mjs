import { test, expect } from "@playwright/test";

const identity = { username: "fixture", displayName: "合成学生", authorities: ["ROLE_STUDENT", "enrollment:read", "enrollment:write"] };
const loginEnvelope = { code: "OK", data: { accessToken: "fixture-access", refreshToken: "fixture-refresh", user: identity } };

async function login(page) {
  await page.route("**/api/v1/auth/login", route => route.fulfill({ json: loginEnvelope }));
  await page.route("**/api/v1/terms", route => route.fulfill({
    json: { code: "OK", data: [{ id: 1, code: "FIXTURE", name: "合成学期" }] }
  }));
  await page.route("**/api/v1/enrollment/realtime-rounds?*", route => route.fulfill({
    json: { code: "OK", data: [{ id: 1, phase: "SECOND",
      opensAt: "2026-09-01T00:00:00Z", closesAt: "2027-09-01T00:00:00Z" }] }
  }));
  await page.goto("/realtime");
  await expect(page).toHaveURL(/\/login$/);
  await page.getByLabel("账号", { exact: true }).fill("fixture");
  await page.getByLabel("密码", { exact: true }).fill("synthetic");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.getByRole("link", { name: "实时选课" }).click();
  await page.getByLabel("轮次编号").fill("1");
  await page.getByLabel("教学班编号").fill("9223372036854775807");
}

for (const [status, code, message] of [
  [403, "AUTH_403", "没有访问权限"],
  [409, "ENROLLMENT_FULL", "教学班名额已满"],
  [422, "ENROLLMENT_INELIGIBLE", "不符合选课资格"],
  [429, "ENROLLMENT_RATE_LIMITED", "请求过于频繁"],
  [503, "ENROLLMENT_UNAVAILABLE", "选课服务暂不可用"]
]) {
  test(`displays HTTP ${status} without claiming confirmation`, async ({ page }) => {
    await login(page);
    await page.route("**/api/v1/enrollment/registrations", route =>
      route.fulfill({ status, json: { code, message, data: null, traceId: "synthetic-trace" } }));
    await page.getByRole("button", { name: "实时选课", exact: true }).click();
    await expect(page.getByRole("alert")).toContainText(message);
    await expect(page.getByText("已确认（CONFIRMED）")).toHaveCount(0);
  });
}

test("expired access refreshes once and reuses the exact idempotency key and int64 request", async ({ page }) => {
  await login(page);
  const keys = [];
  let refreshCount = 0;
  await page.route("**/api/v1/auth/refresh", async route => {
    refreshCount++;
    await route.fulfill({ json: { ...loginEnvelope, data: { ...loginEnvelope.data, accessToken: "fixture-rotated" } } });
  });
  await page.route("**/api/v1/enrollment/registrations", async route => {
    expect(route.request().postData()).toContain('"teachingClassId":9223372036854775807');
    keys.push(route.request().headers()["idempotency-key"]);
    if (keys.length === 1) return route.fulfill({ status: 401, json: { code: "AUTH_401", message: "已过期" } });
    await route.fulfill({ status: 202, body: '{"code":"OK","data":{"requestId":"demo-request","teachingClassId":9223372036854775807,"status":"ACCEPTED"}}', contentType: "application/json" });
  });
  await page.getByRole("button", { name: "实时选课", exact: true }).click();
  await expect(page.getByText("已受理，等待确认（ACCEPTED）")).toBeVisible();
  expect(keys).toHaveLength(2);
  expect(keys[0]).toBeTruthy();
  expect(keys[0]).toEqual(keys[1]);
  expect(refreshCount).toBe(1);
});

test("locks duplicate clicks and retries an interrupted transport with the same key", async ({ page }) => {
  await login(page);
  let release;
  const pending = new Promise(resolve => { release = resolve; });
  const keys = [];
  await page.route("**/api/v1/enrollment/registrations", async route => {
    keys.push(route.request().headers()["idempotency-key"]);
    if (keys.length === 1) {
      await pending;
      return route.abort("timedout");
    }
    await route.fulfill({ status: 202, json: { code: "OK", data: {
      requestId: "demo-request", teachingClassId: 3, status: "ACCEPTED"
    } } });
  });
  const submit = page.getByRole("button", { name: "实时选课", exact: true });
  await submit.click();
  await expect(submit).toBeDisabled();
  await submit.dispatchEvent("click");
  release();
  await expect(page.getByRole("alert")).toContainText("超时");
  expect(keys).toHaveLength(1);
  await submit.click();
  await expect(page.getByText("已受理，等待确认（ACCEPTED）")).toBeVisible();
  expect(keys[0]).toEqual(keys[1]);
});

test("shows request outcomes and wraps a narrow timetable", async ({ page }) => {
  await login(page);
  for (const status of ["PROCESSING", "CONFIRMED", "REJECTED", "NEED_RECONCILE"]) {
    await page.route(`**/api/v1/enrollment/requests/demo-${status}`, route => route.fulfill({
      json: { code: "OK", data: { requestId: "demo-" + status, status, teachingClassId: 3 } }
    }));
    await page.getByLabel("请求编号", { exact: true }).fill("demo-" + status);
    await page.getByRole("button", { name: "查询请求状态" }).click();
    await expect(page.getByText(new RegExp("（" + status + "）"))).toBeVisible();
  }
  await page.setViewportSize({ width: 360, height: 750 });
  await page.route("**/api/v1/timetables/me?*", route => route.fulfill({ json: {
    code: "OK", data: { termCode: "FIXTURE", week: 1, revision: 1, lessons: [{
      teachingClassId: 3, date: "2026-09-07", courseName: "LONG".repeat(60), firstPeriod: 1, lastPeriod: 3,
      startsAt: "08:00:00", endsAt: "10:35:00", roomCode: "ROOM", campusCode: "CAMPUS"
    }] }
  } }));
  await page.getByRole("link", { name: "周课表" }).click();
  await page.getByLabel("学期代码").fill("FIXTURE");
  await page.getByRole("button", { name: "查询", exact: true }).click();
  await expect(page.getByText(/第 1–3 节/)).toBeVisible();
  for (const width of [360, 1440]) {
    await page.setViewportSize({ width, height: 750 });
    expect(await page.locator("body").evaluate(body => body.scrollWidth <= body.clientWidth)).toBe(true);
  }
});

test("recovers from a timetable 404 and distinguishes a published empty week", async ({ page }, testInfo) => {
  await login(page);
  let attempts = 0;
  await page.route("**/api/v1/timetables/me?*", route => {
    if (++attempts === 1) {
      return route.fulfill({ status: 404, json: { code: "COMMON_404", message: "不存在", data: null } });
    }
    return route.fulfill({ json: {
      code: "OK", data: { termCode: "FIXTURE", week: 1, revision: 1, lessons: [] }
    } });
  });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("link", { name: "周课表" }).click();
  await page.getByLabel("学期代码").fill("FIXTURE");
  const query = page.getByRole("button", { name: "查询", exact: true });
  await query.click();
  await expect(page.getByRole("alert")).toHaveText("该学期暂无已发布课表。");
  await query.click();
  await expect(page.getByText("本周没有课程。")).toBeVisible();
  await expect(page.getByRole("alert")).toHaveCount(0);
  if (process.env.E2E_CAPTURE === "1") {
    await page.screenshot({ path: testInfo.outputPath("student-empty-week.png"), fullPage: true, animations: "disabled" });
  }
});
