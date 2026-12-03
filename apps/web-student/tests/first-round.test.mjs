import assert from "node:assert/strict";
import { test } from "node:test";
import { ApiError, signIn, signOut, submitIntent, validId } from "../src/firstRound.ts";

const date = "2026-01-01T08:01:00Z";
const sample = "9223372036854775807";
function receipt(id, status = "SUBMITTED", trace = "fixture-request") {
  return new Response(`{"code":"OK","traceId":"${trace}","data":{"roundId":101,"teachingClassId":${id},"ruleVersion":3,"status":"${status}","submittedAt":"${date}"}}`);
}

test("validate the whole positive int64 range before sending any request", async t => {
  const fetch = t.mock.method(globalThis, "fetch", () => assert.fail("unexpected request"));
  for (const invalid of ["", "0", "-1", "01", "1.5", "1e3", "9223372036854775808", "2,3"]) {
    await assert.rejects(submitIntent("fixture", invalid, "205"));
    await assert.rejects(submitIntent("fixture", "101", invalid));
  }
  assert.equal(fetch.mock.callCount(), 0);
  assert.ok(validId("1") && validId(sample));
});

test("submit and replay keep exact IDs and original receipt, with a fresh trace", async t => {
  let calls = 0;
  t.mock.method(globalThis, "fetch", async (url, init) => {
    assert.equal(url, "/api/v1/enrollment/intents");
    assert.equal(init.method, "POST");
    assert.equal(init.headers.Authorization, "Bearer fixture");
    assert.equal(init.body, '{"roundId":101,"teachingClassId":9223372036854775807}');
    return receipt(sample, "SUBMITTED", "trace-" + ++calls);
  });
  for (const traceId of ["trace-1", "trace-2"]) {
    assert.deepEqual(await submitIntent("fixture", "101", sample), {
      roundId: "101", teachingClassId: sample, ruleVersion: "3", submittedAt: date, traceId
    });
  }
});

for (const [status, code, hint] of [
  [400, "COMMON_400", "编号"], [401, "AUTH_401", "重新登录"], [403, "AUTH_403", "权限"],
  [404, "COMMON_404", "最新轮次"], [409, "ENROLLMENT_ROUND_CLOSED", "开放时间"],
  [422, "ENROLLMENT_INELIGIBLE", "资格"], [503, "ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE", "重试"],
  [500, "COMMON_500", "重试"]
]) {
  test(`surface reason, action and trace for HTTP ${status}`, async t => {
    t.mock.method(globalThis, "fetch", async () => Response.json({
      code, data: null, message: "合成错误", traceId: "fixture-error"
    }, { status }));
    await assert.rejects(submitIntent("fixture", "101", "205"), error =>
      error instanceof ApiError && error.code === code && error.status === status &&
      error.traceId === "fixture-error" && error.message.includes(hint) && error.message.includes("合成错误"));
  });
}

test("a gateway error, network failure or mismatching receipt never confirms submission", async t => {
  const fetch = t.mock.method(globalThis, "fetch", async () => { throw new TypeError("offline"); });
  await assert.rejects(submitIntent("fixture", "101", "205"), { code: "NETWORK" });
  fetch.mock.mockImplementation(async () => new Response("", { status: 401, headers: { "X-Trace-Id": "gateway" } }));
  await assert.rejects(submitIntent("fixture", "101", "205"), { status: 401, traceId: "gateway" });
  fetch.mock.mockImplementation(async () => receipt("206"));
  await assert.rejects(submitIntent("fixture", "101", "205"), { code: "INVALID_RECEIPT" });
  fetch.mock.mockImplementation(async () => receipt("205", "ACCEPTED"));
  await assert.rejects(submitIntent("fixture", "101", "205"), { code: "INVALID_RECEIPT" });
});

test("login requires both student authorities and logout revokes the refresh token", async t => {
  let authorities = ["ROLE_STUDENT"];
  const fetch = t.mock.method(globalThis, "fetch", async (url, init) => {
    assert.equal(url, "/api/v1/auth/login");
    assert.deepEqual(JSON.parse(init.body), { username: "fixture", password: "synthetic" });
    return Response.json({ code: "OK", data: { accessToken: "access", refreshToken: "refresh",
      user: { username: "fixture", authorities } } });
  });
  assert.equal((await signIn("fixture", "synthetic")).canSubmit, false);
  authorities = ["ROLE_STUDENT", "enrollment:write"];
  const session = await signIn("fixture", "synthetic");
  assert.ok(session.canSubmit);
  fetch.mock.mockImplementation(async (url, init) => {
    assert.equal(url, "/api/v1/auth/logout");
    assert.deepEqual(JSON.parse(init.body), { refreshToken: "refresh" });
    return Response.json({ code: "OK", data: null });
  });
  await signOut(session.refreshToken);
});
