import { useState } from 'react'
import { toast } from 'sonner'
import { useShallow } from 'zustand/react/shallow'
import { useRequest } from '@/hooks/use-request'
import { importDataUrls } from '@/api/import-data'
import { Amount } from '@/types/common/amount'
import { ImportDataParsingStatus } from '@/types/import-data'
import { useImportDataEntryStore, useImportDataStore } from '@/store/import-data/import-data'

export function useImportDataActions() {
  const importData = useImportDataStore()
  const { loadingLoad, barrier } = useImportDataEntryStore(
    useShallow((s) => ({ loadingLoad: s.loadingLoad, barrier: s.barrier })),
  )
  // the whole barrier: saving the drafts, the request and the reload
  const [committing, setCommitting] = useState(false)

  const commitRequest = useRequest<void, never, never, { id: string }>(importDataUrls.commit)
  const actualBalanceRequest = useRequest<void, Amount, never, { id: string }>(
    importDataUrls.actualBalance,
  )

  const loading =
    importData.loading ||
    importData.data?.parsingStatus !== ImportDataParsingStatus.DONE ||
    loadingLoad ||
    committing ||
    actualBalanceRequest.loading

  const error = commitRequest.error ?? actualBalanceRequest.error

  /** Commits through the barrier (D-09): drafts are saved first, the page is reloaded with GET after. */
  const commit = async (id: string) => {
    setCommitting(true)
    // useRequest shows its own errors; the barrier's refusals and reload failures are shown here
    let requestFailed = false
    try {
      await barrier(() =>
        commitRequest.submit({ pathParams: { id } }).catch((err: unknown) => {
          requestFailed = true
          throw err
        }),
      )
      toast.success('Import committed')
    } catch (err) {
      if (!requestFailed) toast.error(err instanceof Error ? err.message : String(err))
    } finally {
      setCommitting(false)
    }
  }

  /**
   * Saves the actual balance of a currency and fetches the import (D-70). It does not touch the entries, so
   * it does not go through the barrier; useRequest shows its errors.
   */
  const saveActualBalance = async (id: string, balance: Amount) => {
    try {
      await actualBalanceRequest.submit({ pathParams: { id }, body: balance })
    } catch {
      return
    }
    await importData.fetch()
  }

  return {
    loading,
    committing,
    error,
    commit,
    saveActualBalance,
  }
}
