package ru.iopump.qa.allure.entity;

/**
 * Status of a run. A file push re-opens a COMPLETED or FAILED run (W08).
 */
public enum RunStatus {
    OPEN,
    COMPLETING,
    COMPLETED,
    FAILED,
    ABORTED,
    EXPIRED;

    /** True when the run takes result files without a re-open. A push to a COMPLETED or FAILED run re-opens it. */
    public boolean acceptsFiles() {
        return this == OPEN || this == COMPLETING;
    }

    /** True when a push or an open/join of the run is refused with 409 and cannot work again. */
    public boolean isDeadForPush() {
        return this == ABORTED || this == EXPIRED;
    }
}
