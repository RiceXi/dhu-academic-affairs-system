import assert from "node:assert/strict";
import test from "node:test";
import { parseJson } from "../src/api.ts";

test("preserves exact int64 IDs and keeps safe timetable and paging values usable", () => {
  const result = parseJson('{"id":9223372036854775807,"firstPeriod":1,"lastPeriod":3,"page":2,"credits":2.5}');
  assert.equal(result.id, 9223372036854775807n);
  assert.equal(result.page - 1, 1);
  assert.equal(Math.max(result.firstPeriod, result.lastPeriod), 3);
  assert.equal(result.credits, 2.5);
});
