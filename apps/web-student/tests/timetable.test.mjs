import assert from "node:assert/strict";
import { test } from "node:test";
import { layoutWeek } from "../src/timetable.ts";

test("groups published dates by UTC weekday and separates overlapping spans", () => {
  const lesson = (id, date, firstPeriod, lastPeriod) => ({ teachingClassId: id, date, firstPeriod, lastPeriod });
  const days = layoutWeek([
    lesson(9223372036854775807n, "2026-09-07", 1, 3),
    lesson(2, "2026-09-07", 3, 4),
    lesson(3, "2026-09-07", 5, 6),
    lesson(4, "2026-09-13", 1, 1)
  ]);
  assert.deepEqual(days[0].entries.map(entry => [entry.lane, entry.overlaps]), [[1, true], [2, true], [1, false]]);
  assert.match(days[0].entries[0].key, /^9223372036854775807/);
  assert.equal(days[6].entries[0].lesson.teachingClassId, 4);
  assert.equal(days[1].entries.length, 0);
});
