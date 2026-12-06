package ru.iopump.qa.allure.security;

import org.springframework.test.context.TestPropertySource;

/** Run API security in the legacy mode {@code basic.auth.enable=true}. */
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-sec-legacy;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=true",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunApiSecurityLegacyTest extends RunApiSecurityTestBase {
}
