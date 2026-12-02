package com.dhu.courseselection.enrollment.selection;

import java.util.OptionalLong;

/** Maps a verified campus subject to a student; empty means a confirmed missing binding. */
public interface StudentIdentityLookup {
    OptionalLong findStudentId(String subject);
}
