package com.dhu.courseselection.enrollment.selection;

import java.util.Optional;

/** Includes closed rounds so that accepted submissions can still be replayed. */
public interface FirstRoundLookup {
    Optional<FirstRound> find(long roundId);
}
