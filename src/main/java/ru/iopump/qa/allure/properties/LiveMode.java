package ru.iopump.qa.allure.properties;

/**
 * How the live render of an OPEN run writes the attachments (property {@code allure.run.live.mode}).
 */
public enum LiveMode {
    /** A live version holds only the report JSON. The attachments are served from the run segments. */
    INCREMENTAL,
    /** A live version holds a copy of each attachment, as the final report does. */
    FULL
}
