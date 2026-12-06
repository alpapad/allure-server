package ru.iopump.qa.allure.properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AllurePropertiesStableUidsTest {

    @Test
    void defaultIsFalse() {
        assertThat(new AllureProperties.Reports().stableUids()).isFalse();
        assertThat(new AllureProperties.Reports("d", "p", 1).stableUids()).isFalse();
    }

    @Test
    void bindsTheProperty() {
        final Binder binder = new Binder(new MapConfigurationPropertySource(Map.of(
            "allure.reports.dir", "d/", "allure.reports.path", "p/", "allure.reports.history-level", "5",
            "allure.reports.stable-uids", "true")));

        final AllureProperties.Reports reports = binder.bind("allure.reports", AllureProperties.Reports.class).get();

        assertThat(reports.stableUids()).isTrue();
    }
}
