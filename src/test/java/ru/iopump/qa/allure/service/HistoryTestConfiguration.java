package ru.iopump.qa.allure.service;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** The beans that {@link HistoryService} needs in a JPA slice test (a slice has no Jackson auto configuration). */
@TestConfiguration(proxyBeanMethods = false)
public class HistoryTestConfiguration {

    @Bean
    public ObjectMapper historyTestObjectMapper() {
        return JsonMapper.builder().build();
    }
}
