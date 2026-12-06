package ru.iopump.qa.allure.service;

import java.io.Serial;

/**
 * The disk (or a configured storage limit) has no room for a push. The API answers 507.
 * The message is for the log only. It is not sent to the client.
 */
public class RunStorageFullException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public RunStorageFullException(String message) {
        super(message);
    }

    public RunStorageFullException(String message, Throwable cause) {
        super(message, cause);
    }

    /** True when the exception, or one of its causes, tells that the disk is full. */
    public static boolean isNoSpace(Throwable error) {
        Throwable current = error;
        for (int depth = 0; current != null && depth < 10; depth++) {
            final String message = current.getMessage();
            if (message != null && message.contains("No space left")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
