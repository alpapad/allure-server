package ru.iopump.qa.allure.service;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Rules for the file names of a run. A name is a key inside a zip segment. It is never a file system name.
 * A name is one plain file name: letters, digits, dot, underscore and dash, 1 to 200 characters, and it starts
 * with a letter or a digit. So a name never has a slash, a backslash, {@code ..}, a drive letter or a NUL.
 */
final class RunFileNames {

    /** Prefix that a zip of allure results can have for all its entries. */
    static final String RESULTS_PREFIX = "allure-results/";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,199}");
    /** The server writes these two files itself. A client must not send them. */
    private static final Set<String> RESERVED = Set.of("ci-executor.json", "executor.json");

    private RunFileNames() {
    }

    /** Result of a check. {@code reason} is null when the name is valid. */
    record Checked(String name, String reason) {
        boolean ok() {
            return reason == null;
        }
    }

    /** Checks a name that comes from a request path, a multipart file name or an entry name without prefix. */
    static Checked validName(String name) {
        if (name == null || !VALID.matcher(name).matches()) {
            return new Checked(name, "invalid name");
        }
        if (RESERVED.contains(name.toLowerCase(Locale.ROOT))) {
            return new Checked(name, "reserved name");
        }
        return new Checked(name, null);
    }

    /** Checks the name of a zip entry. One leading {@code allure-results/} is removed first. */
    static Checked entryName(String zipEntryName) {
        if (zipEntryName == null) {
            return new Checked(null, "invalid name");
        }
        final String stripped = zipEntryName.startsWith(RESULTS_PREFIX)
            ? zipEntryName.substring(RESULTS_PREFIX.length())
            : zipEntryName;
        final Checked checked = validName(stripped);
        return checked.ok() ? checked : new Checked(zipEntryName, checked.reason());
    }

    /** True when the name is the name of a result file of Allure. */
    static boolean isResult(String name) {
        return name.endsWith("-result.json");
    }
}
