package ru.iopump.qa.allure.entity;

/**
 * Status of a run. W07 creates only OPEN and ABORTED. The other values are used by W08.
 */
public enum RunStatus {
    OPEN,
    COMPLETING,
    COMPLETED,
    FAILED,
    ABORTED,
    EXPIRED;

    /** True when the run takes result files now. W08 changes this for the re-open of a COMPLETED run. */
    public boolean acceptsFiles() {
        return this == OPEN || this == COMPLETING;
    }

    /** True when a push or an open/join of the run is refused with 409 and cannot work again. */
    public boolean isDeadForPush() {
        return this == ABORTED || this == EXPIRED;
    }
}
