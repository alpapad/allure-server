package ru.iopump.qa.allure.model;

import java.util.List;

/**
 * Answer to a push of files.
 *
 * @param accepted number of files stored
 * @param replaced number of stored files that had a file with the same name before
 * @param bytes    bytes written to the segment
 * @param rejected files that were not stored, with the reason
 */
public record PushResponse(int accepted, int replaced, long bytes, List<RejectedEntry> rejected) {

    /** A file that was not stored. */
    public record RejectedEntry(String name, String reason) {
    }
}
