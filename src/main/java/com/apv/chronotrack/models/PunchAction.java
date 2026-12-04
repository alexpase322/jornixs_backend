package com.apv.chronotrack.models;

public enum PunchAction {
    CLOCK_IN(EventType.INGRESO),
    START_LUNCH(EventType.INICIO_ALMUERZO),
    END_LUNCH(EventType.FINAL_ALMUERZO),
    CLOCK_OUT(EventType.SALIDA),
    /** Leaving while still on lunch: the worker never recorded coming back. */
    LEAVE_FROM_LUNCH(EventType.SALIDA);

    private final EventType eventType;

    PunchAction(EventType eventType) {
        this.eventType = eventType;
    }

    public EventType getEventType() {
        return eventType;
    }
}
