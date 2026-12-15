package com.evgenltd.financemanager.importexport.historybackfill

import com.evgenltd.financemanager.common.component.DataResponse
import com.evgenltd.financemanager.common.component.SkipLogging
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Manual trigger of the one-time history backfill (C-17). Runs for the tenant of the caller, in the background;
 * progress is in `GET .../history-backfill` and in the log.
 */
@RestController
@DataResponse
@SkipLogging
class HistoryBackfillController(
    private val historyBackfillProcessService: HistoryBackfillProcessService,
) {

    @PostMapping("/api/v1/import-data/history-backfill")
    @PreAuthorize("hasRole('USER')")
    fun start(
        @RequestParam(required = false) batchSize: Int?,
        @RequestParam(required = false) maxBatches: Int?,
    ): HistoryBackfillStartRecord = historyBackfillProcessService.start(batchSize, maxBatches)

    @GetMapping("/api/v1/import-data/history-backfill")
    @PreAuthorize("hasRole('USER')")
    fun status(): HistoryBackfillStatusRecord = historyBackfillProcessService.status()

}
