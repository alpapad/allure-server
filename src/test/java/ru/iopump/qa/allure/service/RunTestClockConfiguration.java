package ru.iopump.qa.allure.service;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** A {@link MutableClock} as the primary clock of a Spring Boot test. The tests move it and call the sweeps. */
@TestConfiguration(proxyBeanMethods = false)
public class RunTestClockConfiguration {

    @Bean
    @Primary
    public MutableClock runTestClock() {
        return new MutableClock();
    }
}
