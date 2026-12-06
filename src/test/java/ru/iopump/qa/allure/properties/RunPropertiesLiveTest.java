package ru.iopump.qa.allure.properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The settings {@code allure.run.live.*}: the defaults, the binding of the kebab-case names and the validation. */
class RunPropertiesLiveTest {

    @Test
    @DisplayName("should have the defaults of the design")
    void defaults() {
        final RunProperties.Live live = new RunProperties().getLive();

        assertThat(live.getMinIntervalSeconds()).isEqualTo(30);
        assertThat(live.getAdaptiveFactor()).isEqualTo(3);
        assertThat(live.getViewerWindowSeconds()).isEqualTo(120);
        assertThat(live.getMaxConcurrent()).isEqualTo(1);
        assertThat(live.isKeepWarm()).isFalse();
        assertThat(live.getKeepWarmWindowMinutes()).isEqualTo(5);
        assertThat(live.getKeepWarmIntervalSeconds()).isEqualTo(30);
        assertThat(live.getKeepVersions()).isEqualTo(2);
        live.validate();
    }

    @Test
    @DisplayName("should bind the kebab-case overrides")
    void overrides() {
        final RunProperties properties = new Binder(new MapConfigurationPropertySource(Map.of(
            "allure.run.live.min-interval-seconds", "5",
            "allure.run.live.adaptive-factor", "4",
            "allure.run.live.viewer-window-seconds", "60",
            "allure.run.live.max-concurrent", "2",
            "allure.run.live.keep-warm", "true",
            "allure.run.live.keep-warm-window-minutes", "9",
            "allure.run.live.keep-warm-interval-seconds", "11",
            "allure.run.live.keep-versions", "3"))).bind("allure.run", RunProperties.class).get();

        final RunProperties.Live live = properties.getLive();
        assertThat(live.getMinIntervalSeconds()).isEqualTo(5);
        assertThat(live.getAdaptiveFactor()).isEqualTo(4);
        assertThat(live.getViewerWindowSeconds()).isEqualTo(60);
        assertThat(live.getMaxConcurrent()).isEqualTo(2);
        assertThat(live.isKeepWarm()).isTrue();
        assertThat(live.getKeepWarmWindowMinutes()).isEqualTo(9);
        assertThat(live.getKeepWarmIntervalSeconds()).isEqualTo(11);
        assertThat(live.getKeepVersions()).isEqualTo(3);
    }

    @Test
    @DisplayName("should refuse a value below 1 with a clear message")
    void validation() {
        final RunProperties.Live live = new RunProperties.Live();
        live.setMaxConcurrent(0);

        assertThatThrownBy(live::validate).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("allure.run.live.max-concurrent must be 1 or more");
        live.setMaxConcurrent(1);
        live.setKeepVersions(0);
        assertThatThrownBy(live::validate).hasMessageContaining("keep-versions");
    }
}
