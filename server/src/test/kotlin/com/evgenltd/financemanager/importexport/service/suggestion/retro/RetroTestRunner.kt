package com.evgenltd.financemanager.importexport.service.suggestion.retro

import com.evgenltd.financemanager.importexport.entity.SuggestionSource
import com.evgenltd.financemanager.importexport.service.suggestion.CategoryCandidate
import com.evgenltd.financemanager.importexport.service.suggestion.CategorySuggester
import com.evgenltd.financemanager.importexport.service.suggestion.LabeledOperation
import com.evgenltd.financemanager.importexport.service.suggestion.NoiseTokenThresholds
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionFacts
import com.evgenltd.financemanager.importexport.service.suggestion.SuggestionParameters
import com.evgenltd.financemanager.operation.entity.OperationType
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max

/** [testTo] null: the date of the last labeled operation; [testFrom] null: [testMonths] before [testTo]. */
data class RetroTestSettings(
    val testFrom: LocalDate?,
    val testTo: LocalDate?,
    val testMonths: Long,
    val targetPrecision: Double,
    val report: Path,
)

/** The test period and the data of the retro test. */
data class RetroData(
    val testFrom: LocalDate,
    val testTo: LocalDate,
    val operations: List<RetroOperation<UUID>>,
    val categoryNames: Map<UUID, String>,
)

/**
 * Loads the labeled history of all tenants in one read-only transaction, runs the retro test and writes the report.
 *
 * The history is read with plain SQL and the tenant column: no Hibernate tenant filter is involved, which is the view
 * of the root tenant (all tenants at once, C-17), and every tenant is replayed on its own history only ([replay]).
 * The filter is that of `SuggestionHistoryRepository` (C-21): expenses and incomes with `operation_data` whose counter
 * account has the type of the operation and is not deleted.
 *
 * The report holds aggregates and, for errors, normalized keys and category names only: no amounts or descriptions.
 */
class RetroTestRunner(
    private val jdbc: JdbcTemplate,
    private val transactionManager: PlatformTransactionManager,
    private val settings: RetroTestSettings,
) {

    private val log: Logger = LoggerFactory.getLogger(RetroTestRunner::class.java)

    fun run() {
        val readOnlyAutoCommit = readOnlyState()
        val transaction = TransactionTemplate(transactionManager).apply { isReadOnly = true }
        val data = transaction.execute {
            val readOnlyTransaction = readOnlyState()
            check(readOnlyAutoCommit == "on" && readOnlyTransaction == "on") {
                "The connection is not read only (auto-commit: $readOnlyAutoCommit, transaction: $readOnlyTransaction)"
            }
            // without a date, the test period ends with the data: months without operations test nothing
            val testTo = settings.testTo ?: lastOperationDate()
            val testFrom = settings.testFrom ?: testTo.minusMonths(settings.testMonths).plusDays(1)
            RetroData(testFrom, testTo, loadOperations(testFrom, testTo), loadCategoryNames())
        }!!
        log.info("Retro test: {} operations loaded, connection read only", data.operations.size)

        val report = RetroReport(data, settings).build()
        Files.createDirectories(settings.report.toAbsolutePath().parent)
        Files.writeString(settings.report, report)
        log.info("Retro test: report written to {}", settings.report.toAbsolutePath())
    }

    private fun readOnlyState(): String? = jdbc.queryForObject("show transaction_read_only", String::class.java)

    private fun lastOperationDate(): LocalDate = jdbc.queryForObject(
        """
        select max(o.date)
        from operations o
        join operation_data d on d.id = o.operation_data_id
        join accounts counter on counter.id = case when o.type = 'EXPENSE' then o.account_to_id else o.account_from_id end
        where o.type in ('EXPENSE', 'INCOME') and counter.type = o.type and counter.deleted = false
        """.trimIndent(),
        LocalDate::class.java,
    ) ?: LocalDate.now()

    private fun loadOperations(testFrom: LocalDate, testTo: LocalDate): List<RetroOperation<UUID>> = jdbc.query(
        """
        select
            o.tenant,
            o.date,
            o.type,
            counter.id as category,
            case when o.type = 'EXPENSE' then o.account_from_id else o.account_to_id end as own_account,
            d.merchant,
            d.counterparty,
            d.mcc,
            d.bank_category,
            exists (
                select 1 from import_data_entries e where e.operation_id = o.id and e.auto_assign_source is not null
            ) as self_assigned
        from operations o
        join operation_data d on d.id = o.operation_data_id
        join accounts counter on counter.id = case when o.type = 'EXPENSE' then o.account_to_id else o.account_from_id end
        where o.type in ('EXPENSE', 'INCOME')
            and counter.type = o.type
            and counter.deleted = false
            and o.date >= ?
            and o.date <= ?
        order by o.tenant, o.date, o.id
        """.trimIndent(),
        { rs, _ ->
            val date = rs.getObject("date", LocalDate::class.java)
            RetroOperation(
                tenant = rs.getString("tenant") ?: "",
                date = date,
                facts = SuggestionFacts(
                    type = OperationType.valueOf(rs.getString("type")),
                    merchant = rs.getString("merchant"),
                    counterparty = rs.getString("counterparty"),
                    mcc = rs.getString("mcc"),
                    bankCategory = rs.getString("bank_category"),
                ),
                category = rs.getObject("category", UUID::class.java),
                batch = "${rs.getString("own_account")}:${YearMonth.from(date)}",
                testable = !rs.getBoolean("self_assigned"),
            )
        },
        // the history of the first test day: the year before it
        testFrom.minus(SuggestionParameters().historyPeriod).minusDays(1),
        testTo,
    )

    private fun loadCategoryNames(): Map<UUID, String> = jdbc
        .query("select id, name from accounts where type in ('EXPENSE', 'INCOME')") { rs, _ ->
            rs.getObject("id", UUID::class.java) to rs.getString("name")
        }
        .toMap()
}

/** Runs the grid and renders the Markdown report. */
private class RetroReport(private val data: RetroData, private val settings: RetroTestSettings) {

    private val log: Logger = LoggerFactory.getLogger(RetroReport::class.java)
    private val out = StringBuilder()
    private val operations = data.operations
    private val testFrom = data.testFrom
    private val testTo = data.testTo
    private val target = settings.targetPrecision

    fun build(): String {
        val started = System.nanoTime()
        val baseline = SuggestionParameters()
        val baselineObservations = timed("baseline replay") { replay(operations, testFrom, testTo, baseline) }

        minGain = max(1, ceil(baselineObservations.size * MIN_GAIN_SHARE).toInt())

        // A: half-life with the starting noise thresholds
        val stageA = grid("A: half-life", HALF_LIVES.map { baseline.copy(halfLifeDays = it) })
        val halfLifeA = choose(stageA, baseline).parameters.halfLifeDays

        // B: noise thresholds with the half-life of A
        val stageB = grid("B: noise", (NOISE_GRID + NO_NOISE).map { baseline.copy(halfLifeDays = halfLifeA, noise = it) })
        val noiseB = choose(stageB, baseline.copy(halfLifeDays = halfLifeA)).parameters.noise

        // C: half-life again with the noise of B
        val stageC = grid("C: half-life", HALF_LIVES.map { baseline.copy(halfLifeDays = it, noise = noiseB) })
        val chosen = choose(stageC, baseline.copy(halfLifeDays = halfLifeA, noise = noiseB))
        // as for the half-life and the noise: the thresholds in the code stay unless the best pair gains minGain operations
        val inCode = chosen.points.firstOrNull {
            it.minKeyOperations == baseline.minKeyOperations && it.minLeaderShare == baseline.minLeaderShare &&
                it.stats.precisionLowerBound >= target
        }
        val best = chosen.best?.takeIf { inCode == null || it.stats.assigned - inCode.stats.assigned >= minGain } ?: inCode
        val proposed = chosen.parameters.copy(
            minKeyOperations = best?.minKeyOperations ?: baseline.minKeyOperations,
            minLeaderShare = best?.minLeaderShare ?: baseline.minLeaderShare,
        )
        val proposedObservations = timed("proposed replay") { replay(operations, testFrom, testTo, proposed) }

        header()
        dataSection(baselineObservations)
        cascadeSection(baseline, baselineObservations)
        parametersSection("Текущие параметры (C-09, C-16, C-28)", baseline, baselineObservations)
        marginalSection(baseline, baselineObservations)
        stageASection(stageA, halfLifeA)
        stageBSection(stageB, noiseB)
        stageCSection(stageC, chosen)
        proposalSection(baseline, baselineObservations, proposed, proposedObservations)
        parametersSection("Предлагаемые параметры", proposed, proposedObservations)
        if (proposed.halfLifeDays != baseline.halfLifeDays || proposed.noise != baseline.noise) {
            marginalSection(proposed, proposedObservations)
        }
        noiseTokensSection(baseline, proposed)
        errorsSection(baseline, baselineObservations)
        line()
        line("Время прогона: ${(System.nanoTime() - started) / 1_000_000_000} с.")
        return out.toString()
    }

    // --- grid ---

    private fun grid(name: String, constructions: List<SuggestionParameters>): List<GridResult> = timed("stage $name") {
        gridSearch(operations, testFrom, testTo, constructions, MIN_KEY_OPERATIONS, MIN_LEADER_SHARES, target) {
            it.precisionLowerBound
        }
    }

    /** Smallest gain in auto-assigned operations that justifies leaving the current half-life or noise thresholds. */
    private var minGain = 1

    /**
     * The combination with the most coverage at the target precision (by the lower bound), but the one with the
     * half-life and noise thresholds of [current] unless the best one assigns at least [minGain] more operations:
     * a gain of one or two operations is chance on a test set of a few hundred.
     */
    private fun choose(results: List<GridResult>, current: SuggestionParameters): GridResult {
        fun assigned(result: GridResult) = result.best?.stats?.assigned ?: -1
        val top = results.maxWithOrNull(
            compareBy<GridResult> { assigned(it) }.thenBy { it.best?.stats?.precision ?: 0.0 },
        )!!
        val same = results.firstOrNull {
            it.parameters.halfLifeDays == current.halfLifeDays && it.parameters.noise == current.noise
        } ?: return top
        return if (assigned(top) - assigned(same) >= minGain) top else same
    }

    private fun <T> timed(name: String, block: () -> T): T {
        val started = System.nanoTime()
        return block().also { log.info("Retro test: {} took {} ms", name, (System.nanoTime() - started) / 1_000_000) }
    }

    // --- sections ---

    private fun header() {
        line("# Ретро-тест подбора категорий")
        line()
        line("Сформирован: ${LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)}. CATEGORY_SUGGESTION.md, этап 4 и CQ-08.")
        line()
        line("- Тестовый период: **$testFrom … $testTo**. Каждая тестовая операция подбирается по операциям своего")
        line("  тенанта строго раньше её даты (окно — год до этой даты), шумовые токены — по тому же прошлому и")
        line("  значениям её «импорта» (собственный счёт + месяц).")
        line("- Целевая точность автоназначения: **${pct(target)}** по нижней границе интервала (см. ниже); при ней —")
        line("  максимум покрытия. Период полураспада, пороги шума и пороги источников (предложение) меняются, только если это даёт не меньше $minGain")
        line("  автоназначенных операций (1% тестовых): меньший выигрыш на такой выборке — случайность.")
        line("- Покрытие — доля тестовых операций, получивших категорию автоматически; точность — доля верных среди них.")
        line("  Ячейки сетки: `покрытие / точность (назначено, ошибок)`. «Нижн. граница» — нижняя граница 95%")
        line("  доверительного интервала точности (Уилсон): на малой выборке одна ошибка заметно двигает точность.")
        line("- Соединение только на чтение (`transaction_read_only = on` проверено до чтения).")
        line()
    }

    private fun dataSection(observations: List<RetroObservation<UUID>>) {
        line("## Данные")
        line()
        val tenants = tenantLabels()
        line("| Тенант | Операций загружено | Тестовых | Исключено (назначены подбором) | Тестовых с фактами |")
        line("|---|---|---|---|---|")
        operations.groupBy { it.tenant }.forEach { (tenant, ops) ->
            val inTest = ops.filter { !it.date.isBefore(testFrom) && !it.date.isAfter(testTo) }
            val tests = observations.filter { it.operation.tenant == tenant }
            line(
                "| ${tenants[tenant]} | ${ops.size} | ${tests.size} | ${inTest.count { !it.testable }} | " +
                    "${tests.count { it.operation.hasFacts }} |",
            )
        }
        line()
        line("Факты по месяцам (операции с `operation_data` и живой категорией, все тенанты):")
        line()
        line("| Месяц | Операций | С фактами |")
        line("|---|---|---|")
        operations.groupBy { YearMonth.from(it.date) }.toSortedMap().forEach { (month, ops) ->
            line("| $month | ${ops.size} | ${pct(ops.count { it.hasFacts }.toDouble() / ops.size)} |")
        }
        line()
    }

    private fun parametersSection(
        title: String,
        parameters: SuggestionParameters,
        observations: List<RetroObservation<UUID>>,
    ) {
        line("## $title")
        line()
        line("`${parameters.label()}`")
        line()
        val withFacts = observations.filter { it.operation.hasFacts }
        val all = autoAssignStats(observations, parameters)
        line(
            "Автоназначение (каскад C-28): все тестовые — ${all.cell()}, " +
                "нижн. граница точности ${pct(all.precisionLowerBound)};",
        )
        line("с фактами — ${autoAssignStats(withFacts, parameters).cell()}. По источникам:")
        line()
        val bySource = observations.mapNotNull { observation ->
            cascade<UUID>(parameters)(observation)?.let { it.source to (it.category == observation.actual) }
        }.groupBy({ it.first }, { it.second })
        SuggestionParameters.AUTO_ASSIGN_ORDER.forEach { source ->
            val results = bySource[source].orEmpty()
            line("- $source: ${AutoAssignStats(observations.size, results.size, results.count { it }).cell()}")
        }
        line()
        line(
            "Подсказки по источникам (каждый источник отдельно; «что если» — " +
                "автоназначение лидером одного источника при его порогах):",
        )
        line()
        line("| Источник | Есть кандидаты | Топ-1 | Топ-5 | «Что если» назначал бы |")
        line("|---|---|---|---|---|")
        SuggestionSource.entries.forEach { source ->
            val stats = sourceStats(observations, source)
            line(
                "| $source | ${pct(stats.share(stats.covered))} | ${pct(stats.share(stats.top1))} | " +
                    "${pct(stats.share(stats.top5))} | ${assignmentStats(observations, sourceAlone(parameters, source)).cell()} |",
            )
        }
        val merged = mergedStats(observations)
        line(
            "| Итоговый список (C-19) | ${pct(merged.share(merged.covered))} | ${pct(merged.share(merged.top1))} | " +
                "${pct(merged.share(merged.top5))} | — |",
        )
        line()
        line("Калибровка: точность лидера источника по его уверенности (`верных / всего`):")
        line()
        val buckets = SuggestionSource.entries.associateWith { calibration(observations, it) }
        line("| Уверенность | " + SuggestionSource.entries.joinToString(" | ") + " |")
        line("|---|" + SuggestionSource.entries.joinToString("") { "---|" })
        buckets.getValue(SuggestionSource.EXACT_KEY).indices.forEach { index ->
            val bucket = buckets.getValue(SuggestionSource.EXACT_KEY)[index]
            val range = if (bucket.to.isInfinite()) "= ${num(bucket.from)}" else "${num(bucket.from)}…${num(bucket.to)}"
            line(
                "| $range | " + SuggestionSource.entries.joinToString(" | ") { source ->
                    val b = buckets.getValue(source)[index]
                    if (b.count == 0) "—" else "${pct(b.accuracy)} (${b.correct}/${b.count})"
                } + " |",
            )
        }
        line()
    }

    /**
     * Thresholds of the auto-assignment over the replay of [parameters], each against the current pair: what the
     * looser pairs add and how many of the added are wrong (the precision of the margin, not of the whole).
     */
    private fun marginalSection(parameters: SuggestionParameters, observations: List<RetroObservation<UUID>>) {
        line("### Пороги автоназначения при этой конструкции (прирост к текущим ${CURRENT.minKeyOperations} / ${num(CURRENT.minLeaderShare)})")
        line()
        line("| мин. операций | доля лидера | Покрытие / точность | Нижн. граница | Прирост: назначено (из них ошибок) |")
        line("|---|---|---|---|---|")
        val current = autoAssignStats(observations, parameters.copy(minKeyOperations = CURRENT.minKeyOperations, minLeaderShare = CURRENT.minLeaderShare))
        MARGINAL_PAIRS.forEach { (operations, share) ->
            val stats = autoAssignStats(observations, parameters.copy(minKeyOperations = operations, minLeaderShare = share))
            val added = stats.assigned - current.assigned
            val errors = stats.errors - current.errors
            line(
                "| $operations | ${num(share)} | ${stats.cell()} | ${pct(stats.precisionLowerBound)} | " +
                    "${"%+d".format(added)} (${"%+d".format(errors)}) |",
            )
        }
        line()
    }

    private fun stageASection(results: List<GridResult>, chosen: Double) {
        line("## Сетка A: период полураспада (шум — стартовые пороги)")
        line()
        bestTable(results) { halfLifeLabel(it.halfLifeDays) }
        line("Выбран период полураспада **${halfLifeLabel(chosen)}**. Полная сетка порогов при нём:")
        line()
        thresholdMatrix(results.first { it.parameters.halfLifeDays == chosen })
    }

    private fun stageBSection(results: List<GridResult>, chosen: NoiseTokenThresholds) {
        line("## Сетка B: пороги шумовых токенов (C-16)")
        line()
        line("Период полураспада — из сетки A. Первые ${TOP_NOISE_ROWS} по покрытию при целевой точности, затем стартовые")
        line("пороги и вариант без шумовых токенов.")
        line()
        val ranked = results.sortedWith(
            compareByDescending<GridResult> { it.best?.stats?.assigned ?: -1 }.thenByDescending { it.best?.stats?.precision ?: 0.0 },
        )
        val rows = (ranked.take(TOP_NOISE_ROWS) +
            results.filter { it.parameters.noise == NoiseTokenThresholds() || it.parameters.noise == NO_NOISE })
            .distinct()
        bestTable(rows) { it.noise.label() }
        line("Выбраны пороги шума: `${chosen.label()}`. Комбинаций в сетке: ${results.size}.")
        line()
    }

    private fun stageCSection(results: List<GridResult>, chosen: GridResult) {
        line("## Сетка C: период полураспада с порогами шума из B")
        line()
        bestTable(results) { halfLifeLabel(it.halfLifeDays) }
        line("Итог: период полураспада **${halfLifeLabel(chosen.parameters.halfLifeDays)}**. Полная сетка порогов:")
        line()
        thresholdMatrix(chosen)
    }

    private fun proposalSection(
        baseline: SuggestionParameters,
        baselineObservations: List<RetroObservation<UUID>>,
        proposed: SuggestionParameters,
        proposedObservations: List<RetroObservation<UUID>>,
    ) {
        line("## Сравнение: текущие и предлагаемые параметры")
        line()
        line("| Срез | Тестовых | Текущие | Предлагаемые | Нижн. граница точности: текущие / предлагаемые |")
        line("|---|---|---|---|---|")
        fun row(label: String, before: List<RetroObservation<UUID>>, after: List<RetroObservation<UUID>>) {
            val beforeStats = autoAssignStats(before, baseline)
            val afterStats = autoAssignStats(after, proposed)
            line(
                "| $label | ${before.size} | ${beforeStats.cell()} | ${afterStats.cell()} | " +
                    "${pct(beforeStats.precisionLowerBound)} / ${pct(afterStats.precisionLowerBound)} |",
            )
        }
        row("Все", baselineObservations, proposedObservations)
        val baselineByMonth = baselineObservations.groupBy { YearMonth.from(it.operation.date) }
        val proposedByMonth = proposedObservations.groupBy { YearMonth.from(it.operation.date) }
        baselineByMonth.keys.sorted().forEach { month ->
            row(month.toString(), baselineByMonth.getValue(month), proposedByMonth[month].orEmpty())
        }
        val tenants = tenantLabels()
        if (tenants.size > 1) {
            tenants.forEach { (tenant, label) ->
                row(
                    "Тенант $label",
                    baselineObservations.filter { it.operation.tenant == tenant },
                    proposedObservations.filter { it.operation.tenant == tenant },
                )
            }
        }
        line()
    }

    private fun noiseTokensSection(baseline: SuggestionParameters, proposed: SuggestionParameters) {
        val tenant = operations.groupBy { it.tenant }.maxByOrNull { it.value.size }?.key ?: return
        val history = operations
            .filter { it.tenant == tenant }
            .map { LabeledOperation(it.date, it.facts, it.category) }
        val before = CategorySuggester(history, emptyList(), testTo, baseline).noiseTokens
        val after = CategorySuggester(history, emptyList(), testTo, proposed).noiseTokens
        line("## Шумовые токены на $testTo (самый большой тенант, история за год, без импорта)")
        line()
        line("Текущие пороги — ${before.size} токенов, предлагаемые — ${after.size}.")
        line()
        line("- Только при текущих: ${tokens(before - after)}")
        line("- Только при предлагаемых: ${tokens(after - before)}")
        line()
    }

    private fun errorsSection(parameters: SuggestionParameters, observations: List<RetroObservation<UUID>>) {
        line("## Ошибки автоназначения при текущих параметрах (код)")
        line()
        line(
            "Обезличено: источник, нормализованный ключ (для MCC и bankCategory — значение признака), назначенная и " +
                "фактическая категории; одинаковые строки сгруппированы.",
        )
        line()
        val assignment = cascade<UUID>(parameters)
        val errors = observations.mapNotNull { observation ->
            assignment(observation)?.takeIf { it.category != observation.actual }?.let { observation to it }
        }
        if (errors.isEmpty()) {
            line("Ошибок нет.")
            line()
            return
        }
        line("| Источник | Ключ / признак | Назначено | Фактически | Операций с признаком (лидер / всего) | Доля лидера | Раз |")
        line("|---|---|---|---|---|---|---|")
        errors
            .groupBy { (observation, leader) ->
                listOf(leader.source, if (leader.source == SuggestionSource.EXACT_KEY) observation.key else leader.feature, leader.category, observation.actual)
            }
            .entries
            .sortedByDescending { it.value.size }
            .take(MAX_ERROR_ROWS)
            .forEach { (_, items) ->
                val (observation, leader) = items.first()
                val feature = if (leader.source == SuggestionSource.EXACT_KEY) observation.key else leader.feature
                line(
                    "| ${leader.source} | `$feature` | ${name(leader.category)} | ${name(observation.actual)} | " +
                        "${leader.count} / ${leader.total} | ${num(leader.confidence)} | ${items.size} |",
                )
            }
        line()
    }

    // --- CQ-08 ---

    /**
     * Fallback sources of auto-assignment (CQ-08, C-28): the variants of the cascade against the exact key alone, then
     * the thresholds of the bank category (MCC off) and of the MCC (bank category as in the code).
     */
    private fun cascadeSection(parameters: SuggestionParameters, observations: List<RetroObservation<UUID>>) {
        line("## CQ-08: запасные источники автоназначения")
        line()
        line("Порядок в коде: точный ключ → bankCategory → MCC; запасной назначает, если источники до него не назначили.")
        line("«Добавлено» — к точному ключу без запасных; точность добавленных — со своим")
        line("интервалом Уилсона: запасной источник оправдан, если его назначения не хуже точного ключа сверх случайности")
        line("(верхняя граница интервала добавленных не ниже точности одного точного ключа).")
        line()
        val keyOnly = parameters.withoutFallbacks()
        val keyOnlyStats = autoAssignStats(observations, keyOnly)
        line("| Вариант | Покрытие / точность | Нижн. граница | Добавлено (ош.) | Точность добавленных [интервал] |")
        line("|---|---|---|---|---|")
        fun row(label: String, assignment: Assignment<UUID>, base: Assignment<UUID> = cascade(keyOnly)) {
            val stats = assignmentStats(observations, assignment)
            val change = assignmentChange(observations, base, assignment)
            line(
                "| $label | ${stats.cell()} | ${pct(stats.precisionLowerBound)} | ${change.added} (${change.addedErrors}) | " +
                    "${change.addedStats.interval()} |",
            )
        }
        row("Только точный ключ (до CQ-08)", cascade(keyOnly))
        row("Ключ → bankCategory", cascade(parameters.copy(minMccOperations = SuggestionParameters.NEVER)))
        row("Ключ → MCC", cascade(parameters.copy(minBankCategoryOperations = SuggestionParameters.NEVER)))
        row("**Ключ → bankCategory → MCC (код)**", cascade(parameters))
        row(
            "Ключ → MCC → bankCategory (другой порядок)",
            { observation ->
                listOf(SuggestionSource.EXACT_KEY, SuggestionSource.MCC, SuggestionSource.BANK_CATEGORY)
                    .firstNotNullOfOrNull { source -> observation.leader(source)?.takeIf { parameters.autoAssigns(it) } }
            },
        )
        row("Ключ → bankCategory → MCC, запасные — только если у ключа нет кандидатов", cascadeWithoutKey(parameters))
        line()
        line("Точность одного точного ключа: ${pct(keyOnlyStats.precision)}.")
        line()

        fallbackGrid(
            "bankCategory (MCC выключен)",
            SuggestionSource.BANK_CATEGORY,
            parameters.copy(minMccOperations = SuggestionParameters.NEVER),
            observations,
            keyOnly,
            keyOnlyStats,
        )
        fallbackGrid("MCC (bankCategory — как в коде)", SuggestionSource.MCC, parameters, observations, parameters.copy(minMccOperations = SuggestionParameters.NEVER), keyOnlyStats)
    }

    private fun fallbackGrid(
        title: String,
        source: SuggestionSource,
        base: SuggestionParameters,
        observations: List<RetroObservation<UUID>>,
        before: SuggestionParameters,
        keyOnly: AutoAssignStats,
    ) {
        line("### Пороги запасного источника: $title")
        line()
        line("«Добавлено» — к каскаду без этого источника (${before.fallbackLabel()}).")
        line()
        line("| мин. операций | доля лидера | Покрытие / точность | Нижн. граница | Добавлено (ош.) | Точность добавленных [интервал] |")
        line("|---|---|---|---|---|---|")
        val candidates = FALLBACK_OPERATIONS.flatMap { operations ->
            FALLBACK_SHARES.map { share ->
                val parameters = base.withThresholds(source, operations, share)
                val stats = autoAssignStats(observations, parameters)
                val change = assignmentChange(observations, cascade(before), cascade(parameters))
                Triple(operations to share, stats, change)
            }
        }
        // the most coverage where the whole cascade keeps the target and the added ones are not worse than the key beyond
        // chance; the thresholds in the code stay unless the best gains at least minGain operations (as half-life, noise)
        val acceptable = candidates.filter { (_, stats, change) ->
            stats.precisionLowerBound >= target && (change.added == 0 || change.addedStats.precisionUpperBound >= keyOnly.precision)
        }
        val top = acceptable.maxWithOrNull(
            compareBy<Triple<Pair<Int, Double>, AutoAssignStats, AssignmentChange>> { it.second.assigned }
                .thenBy { it.second.precision }.thenBy { it.first.first }.thenBy { it.first.second },
        )
        val inCode = acceptable.firstOrNull { it.first == base.thresholdPair(source) }
        val chosen = if (top != null && inCode != null && top.second.assigned - inCode.second.assigned < minGain) inCode else top
        candidates.forEach { (thresholds, stats, change) ->
            val mark = if (thresholds == chosen?.first) "**" else ""
            line(
                "| $mark${thresholds.first}$mark | $mark${num(thresholds.second)}$mark | ${stats.cell()} | ${pct(stats.precisionLowerBound)} | " +
                    "${change.added} (${change.addedErrors}) | ${change.addedStats.interval()} |",
            )
        }
        line()
        line(
            "По критерию (нижн. граница каскада ≥ ${pct(target)}, добавленные не хуже ключа сверх случайности, максимум " +
                "покрытия; пороги кода остаются, если лучшие дают меньше $minGain операций сверх них): " +
                (chosen?.let { "**${it.first.first} / ${num(it.first.second)}**" } ?: "источник не оправдан") +
                "; в коде: ${base.thresholdsOf(source)}.",
        )
        line()
    }

    // --- tables ---

    private fun bestTable(results: List<GridResult>, label: (SuggestionParameters) -> String) {
        line("| Вариант | Лучшие пороги (мин. операций, доля) | Покрытие / точность | При текущих порогах (${CURRENT.minKeyOperations}, ${num(CURRENT.minLeaderShare)}) |")
        line("|---|---|---|---|")
        results.forEach { result ->
            val best = result.best
            val current = result.points.first { it.minKeyOperations == CURRENT.minKeyOperations && it.minLeaderShare == CURRENT.minLeaderShare }
            line(
                "| ${label(result.parameters)} | " +
                    (best?.let { "${it.minKeyOperations}, ${num(it.minLeaderShare)}" } ?: "цель не достигнута") +
                    " | ${best?.stats?.cell() ?: "—"} | ${current.stats.cell()} |",
            )
        }
        line()
    }

    private fun thresholdMatrix(result: GridResult) {
        line("| мин. операций \\ доля лидера | " + MIN_LEADER_SHARES.joinToString(" | ") { num(it) } + " |")
        line("|---|" + MIN_LEADER_SHARES.joinToString("") { "---|" })
        MIN_KEY_OPERATIONS.forEach { operations ->
            line(
                "| $operations | " + MIN_LEADER_SHARES.joinToString(" | ") { share ->
                    val point = result.points.first { it.minKeyOperations == operations && it.minLeaderShare == share }
                    val cell = point.stats.cell()
                    if (point == result.best) "**$cell**" else cell
                } + " |",
            )
        }
        line()
    }

    // --- formatting ---

    private fun tenantLabels(): Map<String, String> = operations
        .groupingBy { it.tenant }.eachCount()
        .entries.sortedByDescending { it.value }
        .mapIndexed { index, entry -> entry.key to "T${index + 1}" }
        .toMap()

    private fun name(category: UUID): String = data.categoryNames[category] ?: "?"

    private fun tokens(tokens: Set<String>): String =
        if (tokens.isEmpty()) "—" else tokens.sorted().take(MAX_TOKENS).joinToString(", ") { "`$it`" } +
            if (tokens.size > MAX_TOKENS) " … (ещё ${tokens.size - MAX_TOKENS})" else ""

    private fun line(text: String = "") {
        out.append(text).append('\n')
    }
}

private fun AutoAssignStats.cell(): String = "${pct(coverage)} / ${pct(precision)} ($assigned, ош. $errors)"

/** Precision of the assignments as `p [lower, upper]` of the Wilson interval; total is ignored. */
private fun AutoAssignStats.interval(): String =
    if (assigned == 0) "—" else "${pct(precision)} [${pct(precisionLowerBound)}, ${pct(precisionUpperBound)}]"

private fun SuggestionParameters.label(): String =
    "halfLifeDays=${halfLifeLabel(halfLifeDays)}, minKeyOperations=$minKeyOperations, minLeaderShare=${num(minLeaderShare)}, " +
        "${fallbackLabel()}, noise: ${noise.label()}"

private fun SuggestionParameters.thresholdsOf(source: SuggestionSource): String = when (source) {
    SuggestionSource.EXACT_KEY -> "$minKeyOperations / ${num(minLeaderShare)}"
    SuggestionSource.BANK_CATEGORY ->
        if (minBankCategoryOperations == SuggestionParameters.NEVER) "выключен" else "$minBankCategoryOperations / ${num(minBankCategoryShare)}"
    SuggestionSource.MCC -> if (minMccOperations == SuggestionParameters.NEVER) "выключен" else "$minMccOperations / ${num(minMccShare)}"
    SuggestionSource.SAME_IMPORT -> "не источник каскада"
}

private fun SuggestionParameters.fallbackLabel(): String =
    "bankCategory: ${thresholdsOf(SuggestionSource.BANK_CATEGORY)}, MCC: ${thresholdsOf(SuggestionSource.MCC)}"

private fun NoiseTokenThresholds.label(): String =
    if (this == NO_NOISE) "без шумовых токенов"
    else "minValues=$minValues, minCategorizedValues=$minCategorizedValues, maxLeaderShare=${num(maxLeaderShare)}, " +
        "minValuesWithoutCategories=$minValuesWithoutCategories"

private fun halfLifeLabel(days: Double): String = if (days >= NO_DECAY) "без веса" else num(days)

private fun pct(value: Double): String =
    if (value.isNaN()) "—" else String.format(Locale.ROOT, "%.1f%%", (value * 100).coerceAtLeast(0.0))

private fun num(value: Double): String = String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')

private const val NO_DECAY = 1e9

/** Thresholds now in the code: the report compares every variant with them. */
private val CURRENT = SuggestionParameters()
private val HALF_LIVES = listOf(30.0, 60.0, 90.0, 180.0, 365.0, NO_DECAY)
private val MIN_KEY_OPERATIONS = listOf(1, 2, 3, 4, 5)
private val MIN_LEADER_SHARES = listOf(0.6, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95, 1.0)

/** Thresholds that never call a token noise. */
private val NO_NOISE = NoiseTokenThresholds(minValues = Int.MAX_VALUE, minValuesWithoutCategories = Int.MAX_VALUE)

private val NOISE_GRID: List<NoiseTokenThresholds> = buildList {
    listOf(2, 3, 4, 5).forEach { minValues ->
        listOf(2, 3).forEach { minCategorized ->
            listOf(0.6, 0.7, 0.8, 0.9).forEach { maxLeaderShare ->
                listOf(3, 5, 7, 10).filter { it >= minValues }.forEach { withoutCategories ->
                    add(NoiseTokenThresholds(minValues, minCategorized, maxLeaderShare, withoutCategories))
                }
            }
        }
    }
}

private val FALLBACK_OPERATIONS = listOf(1, 2, 3, 5, 10)
private val FALLBACK_SHARES = listOf(0.8, 0.85, 0.9, 0.95, 1.0)

private val MARGINAL_PAIRS = listOf(
    1 to 0.6, 1 to 0.7, 1 to 0.8, 1 to 0.9,
    2 to 0.6, 2 to 0.7, 2 to 0.8, 2 to 0.85, 2 to 0.9,
    3 to 0.8, 3 to 0.9, 5 to 0.8,
)

/** Share of the test operations a change of the half-life or the noise thresholds must gain to be proposed. */
private const val MIN_GAIN_SHARE = 0.01

private const val TOP_NOISE_ROWS = 15
private const val MAX_ERROR_ROWS = 30
private const val MAX_TOKENS = 40

private fun SuggestionParameters.thresholdPair(source: SuggestionSource): Pair<Int, Double> = when (source) {
    SuggestionSource.EXACT_KEY -> minKeyOperations to minLeaderShare
    SuggestionSource.BANK_CATEGORY -> minBankCategoryOperations to minBankCategoryShare
    SuggestionSource.MCC -> minMccOperations to minMccShare
    SuggestionSource.SAME_IMPORT -> error("SAME_IMPORT is not a source of the cascade")
}
