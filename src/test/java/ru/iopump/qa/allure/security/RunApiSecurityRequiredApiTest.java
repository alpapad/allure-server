package ru.iopump.qa.allure.security;

import org.springframework.test.context.TestPropertySource;

/** Run API security with {@code requireApiAuth} on. */
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-sec-required;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=true",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunApiSecurityRequiredApiTest extends RunApiSecurityTestBase {
}
