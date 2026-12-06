package ru.iopump.qa.allure.entity;

/** Status of one batch of a run. A batch is DONE after its "done" call, and OPEN again after a new push. */
public enum RunBatchStatus {
    OPEN,
    DONE
}
