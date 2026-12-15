package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.user.component.ROOT_TENANT
import com.evgenltd.financemanager.user.component.currentTenant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.util.UUID

class HistoryBackfillStartupTest {

    private val processService = mock<HistoryBackfillProcessService>()

    @Test
    fun `onApplicationReady - runs the backfill under the root tenant`() {
        var tenant: UUID? = null
        whenever(processService.run()).thenAnswer {
            tenant = currentTenant()
            HistoryBackfillSummary()
        }

        HistoryBackfillStartup(processService).onApplicationReady()

        verify(processService).run()
        assertThat(tenant).isEqualTo(ROOT_TENANT)
        assertThat(currentTenant()).isNull()
    }

    @Test
    fun `history-backfill enabled - on by default, off by property`() {
        val runner = ApplicationContextRunner()
            .withBean(HistoryBackfillProcessService::class.java, { processService })
            .withUserConfiguration(HistoryBackfillStartup::class.java)

        runner.run { assertThat(it).hasSingleBean(HistoryBackfillStartup::class.java) }
        runner.withPropertyValues("history-backfill.enabled=false")
            .run { assertThat(it).doesNotHaveBean(HistoryBackfillStartup::class.java) }
    }
}
