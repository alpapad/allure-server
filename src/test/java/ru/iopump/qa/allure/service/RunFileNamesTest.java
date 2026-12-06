package ru.iopump.qa.allure.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RunFileNamesTest {

    @ParameterizedTest
    @ValueSource(strings = {"a-result.json", "0d54ee65-6b95-4cc8-90ac-889b6105b0d4-attachment.png", "A.b_c-d", "1"})
    @DisplayName("should accept a plain file name")
    void validNames(String name) {
        assertThat(RunFileNames.validName(name).ok()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "..", ".", "a/b", "/a", "a\\b", ".hidden", "%2e%2e", "a%2Fb", "a\0b", "a b", "C:x",
        "a\n", "-a", "_a"})
    @DisplayName("should refuse a name with a slash, a backslash, .., a leading dot, a NUL or another bad character")
    void invalidNames(String name) {
        final RunFileNames.Checked checked = RunFileNames.validName(name);
        assertThat(checked.ok()).as(name).isFalse();
        assertThat(checked.reason()).isEqualTo("invalid name");
    }

    @Test
    @DisplayName("should refuse a name of 201 characters and accept one of 200")
    void length() {
        assertThat(RunFileNames.validName("a".repeat(200)).ok()).isTrue();
        assertThat(RunFileNames.validName("a".repeat(201)).ok()).isFalse();
    }

    @Test
    @DisplayName("should refuse the reserved names, also in another case")
    void reserved() {
        assertThat(RunFileNames.validName("ci-executor.json").reason()).isEqualTo("reserved name");
        assertThat(RunFileNames.validName("executor.json").reason()).isEqualTo("reserved name");
        assertThat(RunFileNames.validName("Executor.JSON").reason()).isEqualTo("reserved name");
        assertThat(RunFileNames.validName("null").ok()).isTrue();
        assertThat(RunFileNames.validName(null).ok()).isFalse();
    }

    @Test
    @DisplayName("should remove one allure-results/ prefix and refuse other folders, absolute names and zip-slip")
    void entryNames() {
        assertThat(RunFileNames.entryName("a-result.json").name()).isEqualTo("a-result.json");
        assertThat(RunFileNames.entryName("allure-results/a-result.json").name()).isEqualTo("a-result.json");
        assertThat(RunFileNames.entryName("allure-results/allure-results/a.json").ok()).isFalse();
        assertThat(RunFileNames.entryName("other/a.json").ok()).isFalse();
        assertThat(RunFileNames.entryName("/etc/passwd").ok()).isFalse();
        assertThat(RunFileNames.entryName("C:\\x.json").ok()).isFalse();
        assertThat(RunFileNames.entryName("../x").ok()).isFalse();
        assertThat(RunFileNames.entryName("allure-results/../x").ok()).isFalse();
        assertThat(RunFileNames.entryName("allure-results/executor.json").reason()).isEqualTo("reserved name");
        assertThat(RunFileNames.entryName("../x").name()).isEqualTo("../x");
    }
}
