package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.user.component.ROOT_TENANT
import com.evgenltd.financemanager.user.component.withMdc
import com.evgenltd.financemanager.user.component.withRootTenant
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component

/**
 * Starts the history backfill (C-17) once the application is ready, in the background, under the root tenant:
 * Hibernate does not filter by tenant there, so the history of every tenant is processed (as scheduled tasks do).
 * Turned off with `history-backfill.enabled=false`; integration tests turn it off in their base classes.
 */
@Component
@ConditionalOnProperty(name = ["history-backfill.enabled"], havingValue = "true", matchIfMissing = true)
class HistoryBackfillStartup(
    private val historyBackfillProcessService: HistoryBackfillProcessService,
) {

    @Async
    @EventListener(ApplicationReadyEvent::class)
    fun onApplicationReady() {
        withRootTenant {
            withMdc(tenant = ROOT_TENANT) {
                historyBackfillProcessService.run()
            }
        }
    }

}
