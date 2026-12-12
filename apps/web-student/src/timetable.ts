export interface Lesson {
  teachingClassId: number | bigint;
  courseCode: string;
  courseName: string;
  date: string;
  firstPeriod: number | bigint;
  lastPeriod: number | bigint;
  startsAt: string;
  endsAt: string;
  roomCode: string;
  campusCode: string;
}

export interface Timetable {
  termCode: string;
  revision: number | bigint;
  week: number;
  lessons: Lesson[];
}

export const weekDays = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];

export function layoutWeek(lessons: Lesson[]) {
  // The API preserves integer tokens as bigint. Only the bounded period numbers need conversion.
  const ordered = lessons.map(lesson => ({
    ...lesson,
    firstPeriod: Number(lesson.firstPeriod),
    lastPeriod: Number(lesson.lastPeriod)
  })).sort((a, b) => a.firstPeriod - b.firstPeriod || a.lastPeriod - b.lastPeriod);
  return weekDays.map((_, day) => {
    const daily = ordered.filter(lesson => (new Date(lesson.date + "T00:00:00Z").getUTCDay() + 6) % 7 === day);
    const laneEnds: number[] = [];
    const entries = daily.map((lesson, index) => {
      let lane = laneEnds.findIndex(end => end < lesson.firstPeriod);
      if (lane === -1) lane = laneEnds.length;
      laneEnds[lane] = lesson.lastPeriod;
      return {
        lesson,
        key: [lesson.teachingClassId, lesson.date, lesson.firstPeriod, index].join("/"),
        lane: lane + 1,
        overlaps: daily.some((other, i) => i !== index &&
          other.firstPeriod <= lesson.lastPeriod && other.lastPeriod >= lesson.firstPeriod)
      };
    });
    return { lanes: Math.max(1, laneEnds.length), entries };
  });
}
