'use client'

import { useCallback, useEffect } from 'react'
import { format, subDays } from 'date-fns'
import { AlertCircleIcon, ArrowRightIcon, Clock3Icon, EyeIcon, PencilIcon } from 'lucide-react'
import { importDataChannels } from '@/api/import-data'
import { OperationIcon } from '@/components/common/icon/operation-icon'
import { Group } from '@/components/common/layout/group'
import { Seek } from '@/components/common/layout/seek'
import { Stack } from '@/components/common/layout/stack'
import { AmountLabel } from '@/components/common/typography/amount-label'
import { Typography } from '@/components/common/typography/typography'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { useSse } from '@/hooks/use-sse'
import { cn, formatDateCommon } from '@/lib/utils'
import { importDataQueue, useImportDataEntryStore, useImportDataStore } from '@/store/import-data'
import { selectImportDataView, ViewRow } from '@/store/import-data-view'
import { AccountReference } from '@/types/account'
import { ImportDataParsingStatus } from '@/types/import-data'
import { openOperationSheet } from '@/app/(protected)/(user)/operation/operation-sheet'
import { ImportDataAccountInput, resolveCounterpartSide } from './import-data-account-input'
import { ImportDataAmounts } from './import-data-amounts'
import { openImportDataEntrySheet } from './import-data-entry-sheet'

export function ImportDataEntries({ id }: { id: string }) {
  const {
    error,
    loadingForward,
    loadingBackward,
    loadingLoad,
    exhaustedForward,
    exhaustedBackward,
    initialized,
    seekForward,
    seekBackward,
    resetData,
    resetDrafts,
    setPathParams,
    setPointer,
    load,
  } = useImportDataEntryStore()
  const view = useImportDataEntryStore(selectImportDataView)
  const { data: importData } = useImportDataStore()

  useEffect(() => {
    resetData()
    resetDrafts()
    setPathParams({ id })
  }, [id, resetData, resetDrafts, setPathParams])

  useEffect(() => {
    if (importData?.id !== id) return
    setPointer(format(subDays(importData.dateRange?.from ?? new Date(), 1), 'yyyy-MM-dd'))
  }, [id, importData?.id, importData?.dateRange?.from, setPointer])

  // Everything that changes the list data goes through the page queue (D-09, D-29). A seek in the
  // same direction is not queued twice while one is waiting to start.
  const queuedSeekForward = useCallback(
    () => importDataQueue.runOnce('seekForward', seekForward),
    [seekForward],
  )
  const queuedSeekBackward = useCallback(
    () => importDataQueue.runOnce('seekBackward', seekBackward),
    [seekBackward],
  )

  useSse<string[]>(
    importDataChannels.entry(id),
    (dates) => void importDataQueue.run(() => load(dates)),
    {
      debounceMs: 400,
      merge: (current, next) => current.concat(next),
    },
  )

  return (
    <Seek
      seekForward={queuedSeekForward}
      seekBackward={queuedSeekBackward}
      error={error}
      loadingForward={loadingForward}
      loadingBackward={loadingBackward}
      exhaustedForward={exhaustedForward}
      exhaustedBackward={exhaustedBackward}
      initialized={initialized}
      loadingLoad={loadingLoad}
      reverse
    >
      {[...view].reverse().map((day) => (
        <Group key={day.date} title={formatDateCommon(day.date)}>
          {day.rows.map((item) => (
            <ImportDataRow key={item.key} item={item} mainAccount={importData?.account} />
          ))}
          <ImportDataAmounts
            label={
              <Typography as="span" variant="small">
                Day total
              </Typography>
            }
            amounts={day.totals.map((total) => total.parsed)}
            // stale until the window is reloaded after the batch
            className={cn('pt-1 pb-3 pr-1 transition-opacity', day.dirty && 'opacity-50')}
          />
        </Group>
      ))}
    </Seek>
  )
}

export function ImportDataRow({
  item,
  mainAccount,
}: {
  item: ViewRow
  mainAccount?: AccountReference
}) {
  const source = item.operation ?? item.entry
  if (!source) return null

  const counterpart = resolveCounterpart(mainAccount?.id, source.accountFrom, source.accountTo)
  const editableEntry =
    !item.operation && item.entry?.date && item.entry.type ? item.entry : undefined
  const counterpartSide =
    editableEntry && mainAccount ? resolveCounterpartSide(editableEntry, mainAccount.id) : undefined
  const showBothAmounts =
    source.amountFrom &&
    source.amountTo &&
    (source.amountFrom.value !== source.amountTo.value ||
      source.amountFrom.currency !== source.amountTo.currency)

  const handleOpen = () => {
    if (item.operation?.id) {
      openOperationSheet(item.operation.id, { readOnly: true })
    } else if (item.entry) {
      openImportDataEntrySheet(item.entry)
    }
  }

  return (
    <Stack
      gap={0}
      className={cn(
        'group min-w-0 border-l-[3px] transition-opacity',
        rowStateClass[resolveRowState(item)],
        rowStatusClass[item.status],
      )}
    >
      <Stack orientation="horizontal" align="center" gap={3} className="min-w-0 py-2.5 pr-1 pl-2">
        {source.type ? (
          <OperationIcon type={source.type} size={16} colored className="shrink-0" />
        ) : (
          <AlertCircleIcon className="size-4 shrink-0 text-muted-foreground" />
        )}

        <Stack orientation="horizontal" align="center" gap={2} className="min-w-0 flex-1">
          {editableEntry && mainAccount && counterpartSide ? (
            <ImportDataAccountInput
              entry={editableEntry}
              mainAccount={mainAccount}
              side={counterpartSide}
            />
          ) : (
            <Typography as="span" variant="muted" className="truncate text-xs">
              {counterpart}
            </Typography>
          )}
          {item.movedTo && (
            <Badge
              variant="outline"
              className="shrink-0"
              title="The entry moves to this date after saving"
            >
              → {formatDateCommon(item.movedTo)}
            </Badge>
          )}
        </Stack>

        <Button
          size="icon"
          variant="ghost"
          className="opacity-0 w-5 h-5 group-hover:opacity-100 transition-opacity shrink-0"
          aria-label={item.operation ? 'View operation' : 'Edit entry'}
          onClick={handleOpen}
        >
          {item.operation ? (
            <EyeIcon className="w-3! h-3!" />
          ) : (
            <PencilIcon className="w-3! h-3!" />
          )}
        </Button>

        <Stack orientation="horizontal" align="center" justify="end" gap={1} className="shrink-0">
          <AmountLabel amount={source.amountFrom} />
          {showBothAmounts && (
            <>
              <ArrowRightIcon className="size-3 text-muted-foreground" />
              <AmountLabel amount={source.amountTo} />
            </>
          )}
        </Stack>
      </Stack>
      {item.status === 'error' && item.entry && (
        <ImportDataRowError id={item.entry.id} error={item.error} />
      )}
    </Stack>
  )
}

/** Second line of a row whose snapshot was rejected: the server text as is (D-32), Retry and Discard. */
function ImportDataRowError({ id, error }: { id: string; error?: string }) {
  const retry = useImportDataEntryStore((s) => s.retry)
  const discard = useImportDataEntryStore((s) => s.discard)
  return (
    <Stack orientation="horizontal" align="center" gap={2} className="min-w-0 pr-1 pb-2 pl-2">
      <AlertCircleIcon className="size-3 shrink-0 text-destructive" />
      <Typography
        as="span"
        variant="small"
        className="min-w-0 flex-1 truncate text-xs text-destructive"
      >
        {error ?? 'Not saved'}
      </Typography>
      <Button size="xs" variant="outline" onClick={() => retry(id)}>
        Retry
      </Button>
      <Button size="xs" variant="ghost" onClick={() => discard(id)}>
        Discard
      </Button>
    </Stack>
  )
}

type ImportDataRowState = 'operation' | 'imported' | 'linked'

function resolveRowState(item: ViewRow): ImportDataRowState {
  if (item.operation && item.entry) return 'linked'
  if (item.operation) return 'operation'
  return 'imported'
}

const rowStateClass: Record<ImportDataRowState, string> = {
  operation: 'border-l-transparent',
  imported:
    'border-dashed border-l-emerald-500 bg-emerald-50 dark:border-l-emerald-400 dark:bg-emerald-950/40',
  linked: 'border-l-blue-500 dark:border-l-blue-400',
}

// applied after the row state class: an error overrides its border and background
const rowStatusClass: Record<ViewRow['status'], string> = {
  none: '',
  saving: 'opacity-60',
  error:
    'border-solid border-l-destructive bg-destructive/5 dark:border-l-destructive dark:bg-destructive/10',
}

export function resolveCounterpart(
  mainAccountId: string | undefined,
  accountFrom: AccountReference | undefined,
  accountTo: AccountReference | undefined,
): string {
  if (accountFrom?.id === mainAccountId) return accountTo?.name ?? 'Unknown account'
  if (accountTo?.id === mainAccountId) return accountFrom?.name ?? 'Unknown account'
  if (accountFrom && accountTo) return `${accountFrom.name} → ${accountTo.name}`
  return accountFrom?.name ?? accountTo?.name ?? 'Unknown account'
}

export function ImportDataStatusPlaceholder({
  status,
  message,
}: {
  status: ImportDataParsingStatus
  message?: string
}) {
  const failed = status === ImportDataParsingStatus.FAILED
  return (
    <Stack align="center" justify="center" gap={3} className="flex-1 p-8 text-center">
      {failed ? (
        <AlertCircleIcon className="size-10 text-destructive" />
      ) : (
        <Clock3Icon className="size-10 text-amber-500" />
      )}
      <Typography variant="large">{failed ? 'Import failed' : 'Import in progress'}</Typography>
      <Typography variant="muted" className="max-w-md">
        {message ?? (failed ? 'The import could not be processed.' : `Current stage: ${status.toLowerCase()}`)}
      </Typography>
    </Stack>
  )
}
