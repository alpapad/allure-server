package ru.iopump.qa.allure.service;

import java.io.Serial;

/** A limit of a run is passed (for example the number of segments). {@link RunService} maps it to 413. */
public class RunLimitException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public RunLimitException(String message) {
        super(message);
    }
}
