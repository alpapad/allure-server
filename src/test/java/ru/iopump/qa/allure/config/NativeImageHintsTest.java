package ru.iopump.qa.allure.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;
import ru.iopump.qa.allure.model.PushResponse;
import ru.iopump.qa.allure.model.RunResponse;

import static org.assertj.core.api.Assertions.assertThat;

class NativeImageHintsTest {

    @Test
    @DisplayName("should register the array types of the REST models, which Jackson 3 builds for record components")
    void modelArrayTypes() {
        final RuntimeHints hints = new RuntimeHints();
        new NativeImageHints().registerHints(hints, getClass().getClassLoader());

        assertThat(RuntimeHintsPredicates.reflection().onType(PushResponse.RejectedEntry[].class)).accepts(hints);
        assertThat(RuntimeHintsPredicates.reflection().onType(RunResponse[].class)).accepts(hints);
    }
}
