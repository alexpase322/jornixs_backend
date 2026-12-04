package com.apv.chronotrack.exception;

/** The punch does not fit the worker's current state (for example, clocking out twice). */
public class PunchNotAllowedException extends IllegalStateException {
    public PunchNotAllowedException(String message) {
        super(message);
    }
}
