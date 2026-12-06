package ru.iopump.qa.allure.config;

import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Configuration;

/**
 * Turns on Spring caching (the {@code CacheManager} comes from {@code spring-boot-starter-cache}).
 * <p>
 * This is not on {@code Application}: Spring Boot 4 test slices ({@code @WebMvcTest}, {@code @DataJpaTest})
 * no longer add a no-op cache manager, so {@code @EnableCaching} on the main class breaks every slice context.
 * Test slices do not scan this class, so they run without caching, as they did on Spring Boot 3.
 */
@Configuration
@EnableCaching
public class CacheConfiguration {
}
