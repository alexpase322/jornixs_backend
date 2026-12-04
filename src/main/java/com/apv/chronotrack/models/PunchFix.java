package com.apv.chronotrack.models;

/** What a worker can change the event they just scanned into. */
public enum PunchFix {
    /** Clock-in becomes a clock-out: they were leaving and never clocked in. */
    FORGOT_CLOCK_IN,
    /** Lunch end becomes a clock-out: they were leaving and never recorded coming back from lunch. */
    LEAVE_FROM_LUNCH,
    /** Clock-out becomes a lunch start. */
    CHANGE_TO_LUNCH,
    /** Lunch start becomes a clock-out. */
    CHANGE_TO_CLOCK_OUT
}
