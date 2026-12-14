'use client'

import { useEffect } from 'react'
import { AlertCircleIcon, Columns2Icon, ListIcon } from 'lucide-react'
import { importDataChannels } from '@/api/import-data'
import { Flow } from '@/components/common/layout/flow'
import { Group } from '@/components/common/layout/group'
import { Stack } from '@/components/common/layout/stack'
import { ReviseBadge } from '@/components/common/typography/revise-badge'
import { Typography } from '@/components/common/typography/typography'
import { Button } from '@/components/ui/button'
import { ButtonGroup } from '@/components/ui/button-group'
import { Skeleton } from '@/components/ui/skeleton'
import { useSse } from '@/hooks/use-sse'
import { cn, formatDateCommon } from '@/lib/utils'
import { useImportDataStore } from '@/store/import-data/import-data'
import { DateRange } from '@/types/common/common'
import { ImportDataParsingStatus } from '@/types/import-data'
import { ImportDataAmountList } from './import-data-amounts'
import type { ImportDataViewMode } from './import-data-entries'

export function ImportDataHeader({
  id,
  view,
  onViewChange,
}: {
  id: string
  /** Current list mode; the switch is shown only when it is given (the list is shown, D-44). */
  view?: ImportDataViewMode
  onViewChange: (view: ImportDataViewMode) => void
}) {
  const { data, loading, error, fetch, setPathParams, reset } = useImportDataStore()

  useEffect(() => {
    reset()
    setPathParams({ id })
    void fetch()
  }, [id, fetch, reset, setPathParams])

  useSse(importDataChannels.data(id), () => void fetch(), {
    debounceMs: 400,
    merge: (_, next) => next,
  })

  if (loading && !data) {
    return (
      <Stack gap={3} className="shrink-0">
        <Skeleton className="h-7 w-56" />
        <Skeleton className="h-5 w-80 max-w-full" />
      </Stack>
    )
  }

  if (error && !data) {
    return (
      <Stack gap={2} className="shrink-0">
        <Typography variant="h3">Import</Typography>
        <Typography variant="muted" className="inline-flex items-center gap-2 text-destructive">
          <AlertCircleIcon className="size-4" />
          {error}
        </Typography>
      </Stack>
    )
  }

  if (!data) return null

  return (
    <header className="shrink-0">
      <Stack gap={3}>
        <Stack orientation="horizontal" align="center" justify="between" gap={4}>
          <Stack orientation="horizontal" align="center" gap={3} className="min-w-0">
            <Typography as="h1" variant="h3" className="min-w-0 truncate">
              {data.account.name}
            </Typography>
            <ReviseBadge reviseDate={data.account.reviseDate} />
          </Stack>
          {view && (
            <ButtonGroup aria-label="View mode" className="hidden shrink-0 md:flex">
              <Button
                size="sm"
                variant={view === 'split' ? 'secondary' : 'outline'}
                aria-pressed={view === 'split'}
                onClick={() => onViewChange('split')}
              >
                <Columns2Icon className="size-3.5" />
                Side by side
              </Button>
              <Button
                size="sm"
                variant={view === 'list' ? 'secondary' : 'outline'}
                aria-pressed={view === 'list'}
                onClick={() => onViewChange('list')}
              >
                <ListIcon className="size-3.5" />
                List
              </Button>
            </ButtonGroup>
          )}
        </Stack>
        {/* counters of the whole import (D-65, D-66); the file name is not stored yet */}
        <Flow align="center" gap={4}>
          {data.dateRange && (
            <Typography as="span" variant="muted" className="text-xs">
              {formatPeriod(data.dateRange)}
            </Typography>
          )}
          {data.parsingStatus === ImportDataParsingStatus.DONE && (
            <>
              <Typography as="span" variant="muted" className="text-xs">
                {data.matchedCount} matched
              </Typography>
              <Typography as="span" variant="muted" className="text-xs">
                {data.newCount} new
              </Typography>
              <Typography
                as="span"
                variant="muted"
                className={cn(
                  'text-xs',
                  data.needCategoryCount > 0 && 'text-amber-600 dark:text-amber-400',
                )}
              >
                {data.needCategoryCount} need category
              </Typography>
            </>
          )}
        </Flow>
        {data.totals.length > 0 && (
          <Group title="Balance before import">
            <ImportDataAmountList amounts={data.totals.map((total) => total.balance)} />
          </Group>
        )}

        {data.message && (
          <Typography
            variant="muted"
            className="inline-flex items-start gap-2 rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2 text-destructive"
          >
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0" />
            {data.message}
          </Typography>
        )}
      </Stack>
    </header>
  )
}

function formatPeriod({ from, to }: DateRange): string {
  if (from === to) return formatDateCommon(from)
  return `${formatDateCommon(from)} – ${formatDateCommon(to)}`
}
