'use client'

import { useEffect, useState } from 'react'
import { useParams } from 'next/navigation'
import { Layout } from '@/components/common/layout/layout'
import { useIsMobile } from '@/hooks/use-mobile'
import { useImportDataStore } from '@/store/import-data/import-data'
import { useOperationPresetStore } from '@/store/operation-preset'
import { ImportDataParsingStatus } from '@/types/import-data'
import {
  ImportDataEntries,
  ImportDataStatusPlaceholder,
  ImportDataViewMode,
} from './import-data-entries'
import { ImportDataEntrySheet } from './import-data-entry-sheet'
import { ImportDataHeader } from './import-data-header'
import { ImportDataLinkingBanner } from './import-data-linking'

import { ImportDataFooter } from '@/app/(protected)/(user)/import-data/[id]/import-data-footer'
import { OperationSheet } from '@/app/(protected)/(user)/operation/operation-sheet'

export default function ImportDataPage() {
  const { id } = useParams<{ id: string }>()
  const { data } = useImportDataStore()
  const presetStore = useOperationPresetStore()
  // the mode is not kept between visits; on mobile only List is available (D-44)
  const [desktopView, setDesktopView] = useState<ImportDataViewMode>('split')
  const isMobile = useIsMobile()
  const view = isMobile ? 'list' : desktopView
  const ready = data?.id === id && data.parsingStatus === ImportDataParsingStatus.DONE

  useEffect(() => {
    if (!data || data.id !== id) return
    presetStore.reset()
    presetStore.setAccount(data.account)
    presetStore.setCurrency(data.currency)
    // The preset actions are stable Zustand actions; only import identity should rehydrate them.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data?.id, id])

  return (
    <Layout className="min-h-0 flex-1 gap-4 md:gap-4">
      <OperationSheet />
      <ImportDataEntrySheet />

      <ImportDataHeader id={id} view={ready ? view : undefined} onViewChange={setDesktopView} />
      {ready ? (
        <>
          <ImportDataLinkingBanner />
          <ImportDataEntries id={id} view={view} />
          <ImportDataFooter id={id} totals={data.totals} />
        </>
      ) : data?.id === id ? (
        <ImportDataStatusPlaceholder status={data.parsingStatus} message={data.message} />
      ) : null}
    </Layout>
  )
}
