package com.dhu.courseselection.enrollment.selection;

import java.util.List;

/** Student-facing summary of configured first-round windows, including closed rounds. */
public interface FirstRoundDirectory {
    List<FirstRound> list(long termId, long after, int limit);
}
