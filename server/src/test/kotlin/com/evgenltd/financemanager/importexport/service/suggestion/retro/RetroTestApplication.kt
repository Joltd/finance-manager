package com.evgenltd.financemanager.importexport.service.suggestion.retro

import org.springframework.boot.WebApplicationType
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration
import org.springframework.context.annotation.Profile
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import java.nio.file.Path
import java.time.LocalDate

const val RETRO_TEST_PROFILE = "retro-test"

/**
 * Entry of the retro test (CATEGORY_SUGGESTION.md, stage 4) on a real database, **read only**. Run with
 * `./gradlew retroTest` and the database config in `SPRING_CONFIG_ADDITIONAL_LOCATION`.
 *
 * Properties (`--args="--retro-test.test-months=3"`): `retro-test.test-to` (default: the date of the last labeled
 * operation), `retro-test.test-from` (default: `test-months` before it), `retro-test.test-months` (4),
 * `retro-test.target-precision` (0.95), `retro-test.report` (`build/retro-test/report.md`).
 *
 * The context holds only a data source, a `JdbcTemplate` and a transaction manager: no component scan, so no web
 * server, Flyway, scheduler, history backfill, batch or integration beans of the application. Not a `@Component`:
 * component scans of the application and of its integration tests never pick it up, and the profile guards it too.
 */
@Profile(RETRO_TEST_PROFILE)
@ImportAutoConfiguration(
    DataSourceAutoConfiguration::class,
    DataSourceTransactionManagerAutoConfiguration::class,
    JdbcTemplateAutoConfiguration::class,
)
class RetroTestApplication

/**
 * Put after the arguments of the caller, so they win over any config file: the connection is read only on the
 * pool (`read-only`) and on the driver (`readOnlyMode=always`: even auto-commit statements run in a read-only
 * transaction); [RetroTestRunner] checks it before reading anything.
 */
private val SAFETY_ARGUMENTS = arrayOf(
    "--spring.main.web-application-type=none",
    "--spring.main.banner-mode=off",
    "--spring.flyway.enabled=false",
    "--spring.sql.init.mode=never",
    "--spring.batch.job.enabled=false",
    "--history-backfill.enabled=false",
    "--spring.datasource.hikari.read-only=true",
    "--spring.datasource.hikari.data-source-properties[readOnlyMode]=always",
    "--spring.datasource.hikari.maximum-pool-size=2",
    "--spring.datasource.hikari.pool-name=retro-test",
    "--logging.config=classpath:retro-test-logback.xml",
)

fun main(args: Array<String>) {
    val context = SpringApplicationBuilder(RetroTestApplication::class.java)
        .profiles(RETRO_TEST_PROFILE)
        .web(WebApplicationType.NONE)
        .run(*args, *SAFETY_ARGUMENTS)

    context.use {
        val environment = it.environment
        val settings = RetroTestSettings(
            testFrom = environment.getProperty("retro-test.test-from")?.let(LocalDate::parse),
            testTo = environment.getProperty("retro-test.test-to")?.let(LocalDate::parse),
            testMonths = environment.getProperty("retro-test.test-months", Long::class.java, 4L),
            targetPrecision = environment.getProperty("retro-test.target-precision", Double::class.java, 0.95),
            report = Path.of(environment.getProperty("retro-test.report", "build/retro-test/report.md")),
        )
        RetroTestRunner(
            it.getBean(JdbcTemplate::class.java),
            it.getBean(PlatformTransactionManager::class.java),
            settings,
        ).run()
    }
}
