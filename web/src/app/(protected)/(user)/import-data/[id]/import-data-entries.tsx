'use client'

import React, { useCallback, useEffect, useState } from 'react'
import { format, isSameYear, parseISO, subDays } from 'date-fns'
import {
  AlertCircleIcon,
  ArrowRightIcon,
  Clock3Icon,
  DatabaseIcon,
  EyeIcon,
  EyeOffIcon,
  Link2Icon,
  Link2OffIcon,
  PencilIcon,
  PlusIcon,
  TriangleAlertIcon,
} from 'lucide-react'
import type { Layout as PanelLayout } from 'react-resizable-panels'
import { useShallow } from 'zustand/react/shallow'
import { importDataChannels } from '@/api/import-data'
import { OperationIcon } from '@/components/common/icon/operation-icon'
import { Group } from '@/components/common/layout/group'
import { Seek } from '@/components/common/layout/seek'
import { Stack } from '@/components/common/layout/stack'
import { AmountLabel } from '@/components/common/typography/amount-label'
import { Typography } from '@/components/common/typography/typography'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { useSse } from '@/hooks/use-sse'
import { cn, formatDateCommon } from '@/lib/utils'
import {
  importDataQueue,
  useImportDataEntryStore,
  useImportDataLinkingStore,
  useImportDataStore,
} from '@/store/import-data'
import { selectImportDataView, ViewDay, ViewRow } from '@/store/import-data-view'
import { AccountReference } from '@/types/account'
import { ImportDataEntryData, ImportDataParsingStatus } from '@/types/import-data'
import { Operation } from '@/types/operation'
import { openOperationSheet } from '@/app/(protected)/(user)/operation/operation-sheet'
import { ImportDataAccountInput, resolveCounterpartSide } from './import-data-account-input'
import { ImportDataAmounts } from './import-data-amounts'
import { defaultColumnsLayout, ImportDataColumns } from './import-data-columns'
import { openImportDataEntrySheet } from './import-data-entry-sheet'
import { ImportDataLinking, useImportDataLinking } from './import-data-linking'

/** Side by side: database operations on the left, import entries on the right; or one list (D-44). */
export type ImportDataViewMode = 'split' | 'list'

export function ImportDataEntries({ id, view }: { id: string; view: ImportDataViewMode }) {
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
    days,
  } = useImportDataEntryStore(useShallow((s) => ({ ...s, days: selectImportDataView(s) })))
  const { data: importData } = useImportDataStore()
  const { entryId: linkingEntryId, cancel: cancelLinking } = useImportDataLinkingStore()
  const linking = useImportDataLinking(linkingEntryId, days, importData?.account.id)
  // column widths are not kept between visits (D-44)
  const [layout, setLayout] = useState<PanelLayout>(defaultColumnsLayout)

  useEffect(() => {
    resetData()
    resetDrafts()
    cancelLinking()
    setPathParams({ id })
  }, [id, resetData, resetDrafts, cancelLinking, setPathParams])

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
    <ImportDataColumns split={view === 'split'} layout={layout} onLayoutChange={setLayout}>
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
        {/* each day is a direct child of the scroll container: Seek keeps the scroll anchored to it */}
        {[...days].reverse().map((day) => (
          <ImportDataDay
            key={day.date}
            day={day}
            view={view}
            mainAccount={importData?.account}
            linking={linking}
          />
        ))}
      </Seek>
    </ImportDataColumns>
  )
}

function ImportDataDay({
  day,
  view,
  mainAccount,
  linking,
}: {
  day: ViewDay
  view: ImportDataViewMode
  mainAccount?: AccountReference
  linking: ImportDataLinking
}) {
  return (
    <Group title={formatDayTitle(day.date)} className="pb-2">
      {/* rows in the order of buildView in both modes (D-45) */}
      <Stack gap={1}>
        {day.rows.map((item) => (
          <ImportDataRow
            key={item.key}
            item={item}
            view={view}
            mainAccount={mainAccount}
            linking={linking}
          />
        ))}
      </Stack>
      <ImportDataAmounts
        label="To add"
        // sum of the entries not linked to an operation (D-47)
        amounts={day.totals.map((total) => total.parsed)}
        // stale until the window is reloaded after the batch
        className={cn('px-2 py-2 transition-opacity', day.dirty && 'opacity-50')}
      />
    </Group>
  )
}

/**
 * linked: an entry with its operation; new: an entry alone; hidden: a hidden entry, left out of totals and
 * commit (D-22); database: a free operation.
 */
type ImportDataRowKind = 'linked' | 'new' | 'hidden' | 'database'

export function ImportDataRow({
  item,
  view,
  mainAccount,
  linking,
}: {
  item: ViewRow
  view: ImportDataViewMode
  mainAccount?: AccountReference
  linking: ImportDataLinking
}) {
  const { link, unlink, hide, unhide } = useImportDataEntryStore(
    useShallow((s) => ({ link: s.link, unlink: s.unlink, hide: s.hide, unhide: s.unhide })),
  )
  const { start: startLinking, cancel: cancelLinking } = useImportDataLinkingStore()
  const { entry, operation } = item
  if (!entry && !operation) return null

  // a linked entry whose operation is not loaded in the window is still linked (D-16); a hidden entry is
  // never linked (D-15)
  const kind: ImportDataRowKind = entry?.operationId
    ? 'linked'
    : entry?.hidden
      ? 'hidden'
      : entry
        ? 'new'
        : 'database'
  // a linked entry is not editable: its fields follow the operation; a hidden one is only restored
  const unlinkedEntry = kind === 'new' ? entry : undefined
  const linkingEntry = linking.entry
  // the entry being linked and the operations it may be linked to
  const source = !!entry && entry.id === linkingEntry?.id
  const target = !entry && !!operation?.id && linking.candidates.has(operation.id)
  const viewButton = operation?.id && (
    <IconAction
      label="View operation"
      onClick={() => openOperationSheet(operation.id!, { readOnly: true })}
    >
      <EyeIcon />
    </IconAction>
  )
  const editButton = unlinkedEntry && (
    <IconAction
      label="Edit entry"
      disabled={!!linkingEntry}
      onClick={() => openImportDataEntrySheet(unlinkedEntry)}
    >
      <PencilIcon />
    </IconAction>
  )
  // stage ignores a snapshot without date or type, so such an entry is not linked
  const linkButton =
    unlinkedEntry?.date && unlinkedEntry.type && !linkingEntry ? (
      <IconAction
        label="Link to an existing operation"
        onClick={() => startLinking(unlinkedEntry.id)}
      >
        <Link2Icon />
      </IconAction>
    ) : undefined
  // stage ignores a snapshot without date or type, so such an entry is not hidden
  const hideButton =
    unlinkedEntry?.date && unlinkedEntry.type && !linkingEntry ? (
      <IconAction label="Hide entry" onClick={() => hide([unlinkedEntry.id])}>
        <EyeOffIcon />
      </IconAction>
    ) : undefined
  const restoreButton = kind === 'hidden' && entry && !linkingEntry && (
    <IconAction label="Restore entry" onClick={() => unhide([entry.id])}>
      <EyeIcon />
    </IconAction>
  )
  const unlinkButton = kind === 'linked' && entry && !linkingEntry && (
    <IconAction label="Unlink from the operation" onClick={() => unlink([entry.id])}>
      <Link2OffIcon />
    </IconAction>
  )
  const candidateButton = target && linkingEntry && operation?.id && (
    <IconAction
      label="Link here"
      onClick={() => {
        link(linkingEntry.id, operation.id!)
        cancelLinking()
      }}
    >
      <Link2Icon />
    </IconAction>
  )
  const errorLine = item.status === 'error' && entry && (
    <ImportDataRowError id={entry.id} error={item.error} />
  )

  if (view === 'list') {
    return (
      <div
        className={cn(
          'min-w-0 rounded-md border-l-[3px] transition-opacity',
          listRowClass[kind],
          rowStatusClass[item.status],
          source && 'ring-1 ring-blue-500',
          target && 'bg-blue-500/5 ring-1 ring-blue-500/30',
        )}
      >
        <Stack orientation="horizontal" align="center" gap={0} className="pl-2">
          <ImportDataRowKindIcon kind={kind} />
          <div className="min-w-0 flex-1">
            <ImportDataRowLine
              source={(operation ?? entry)!}
              unlinkedEntry={unlinkedEntry}
              raw={entry?.raw}
              movedTo={item.movedTo}
              mainAccount={mainAccount}
              // the gutter buttons of Side by side live among the row actions here
              actions={
                <>
                  {candidateButton}
                  {viewButton}
                  {editButton}
                  {hideButton}
                  {restoreButton}
                  {linkButton}
                  {unlinkButton}
                </>
              }
            />
          </div>
        </Stack>
        {errorLine}
      </div>
    )
  }

  return (
    <div className="grid grid-cols-[minmax(0,calc(var(--import-left)_-_1rem))_2rem_minmax(0,1fr)] items-stretch">
      {operation ? (
        <div
          className={cn(
            'min-w-0 self-start rounded-md border bg-muted/15',
            target && 'border-blue-500/40 bg-blue-500/5',
          )}
        >
          <ImportDataRowLine
            source={operation}
            // a free operation shown out of its day after an unlink (the entry has its own chip)
            movedTo={entry ? undefined : item.movedTo}
            mainAccount={mainAccount}
            actions={viewButton}
          />
        </div>
      ) : kind === 'linked' ? (
        <LinkedPlaceholder />
      ) : (
        <EmptySlot />
      )}
      {/* gutter with the link and unlink buttons (D-46) */}
      <div className="pointer-events-none relative z-20 flex min-h-12 items-center justify-center [&_button]:pointer-events-auto [&_button]:bg-background [&_button]:text-blue-500">
        {unlinkButton}
        {candidateButton}
        {linkButton}
      </div>
      {entry ? (
        <div
          className={cn(
            'min-w-0 rounded-md border border-l-[3px] transition-opacity',
            entryCardClass[kind],
            rowStatusClass[item.status],
            source && 'ring-1 ring-blue-500',
          )}
        >
          <ImportDataRowLine
            source={entry}
            unlinkedEntry={unlinkedEntry}
            raw={entry.raw}
            movedTo={item.movedTo}
            mainAccount={mainAccount}
            actions={
              <>
                {editButton}
                {hideButton}
                {restoreButton}
              </>
            }
          />
          {errorLine}
        </div>
      ) : (
        <EmptySlot />
      )}
    </div>
  )
}

/**
 * One line of a row: type, counterpart (the account picker for an unlinked entry), the source line
 * of the file, actions and the amount (D-47).
 */
function ImportDataRowLine({
  source,
  unlinkedEntry,
  raw,
  movedTo,
  mainAccount,
  actions,
}: {
  source: Operation | ImportDataEntryData
  /** Set when the line shows an entry not linked to an operation. */
  unlinkedEntry?: ImportDataEntryData
  raw?: string
  movedTo?: string
  mainAccount?: AccountReference
  actions?: React.ReactNode
}) {
  // an entry without type or date is edited only in the sheet
  const editableEntry = unlinkedEntry?.date && unlinkedEntry.type ? unlinkedEntry : undefined
  const counterpartSide =
    editableEntry && mainAccount ? resolveCounterpartSide(editableEntry, mainAccount.id) : undefined
  const counterpartMissing = !!editableEntry && !!counterpartSide && !editableEntry[counterpartSide]
  const showBothAmounts =
    source.amountFrom &&
    source.amountTo &&
    (source.amountFrom.value !== source.amountTo.value ||
      source.amountFrom.currency !== source.amountTo.currency)

  return (
    <div className="grid min-h-12 min-w-0 grid-cols-[1rem_minmax(0,1fr)] items-center gap-x-2 gap-y-1 px-3 py-2 md:flex md:gap-2">
      {source.type && source.date ? (
        <OperationIcon type={source.type} className="size-3.5 shrink-0 text-muted-foreground" />
      ) : (
        <Tooltip>
          <TooltipTrigger asChild>
            <span role="img" aria-label="No type or date">
              <TriangleAlertIcon className="size-3.5 text-amber-500" />
            </span>
          </TooltipTrigger>
          <TooltipContent>No type or date: edit the entry</TooltipContent>
        </Tooltip>
      )}

      <Stack
        orientation="horizontal"
        align="center"
        gap={2}
        className={cn('min-w-0', raw ? 'md:w-44 md:shrink-0' : 'md:flex-1')}
      >
        {editableEntry && mainAccount && counterpartSide ? (
          <ImportDataAccountInput
            entry={editableEntry}
            mainAccount={mainAccount}
            side={counterpartSide}
            className="min-w-0 flex-1"
          />
        ) : (
          <Typography as="span" variant="small" className="min-w-0 truncate text-xs">
            {resolveCounterpart(mainAccount?.id, source.accountFrom, source.accountTo)}
          </Typography>
        )}
        {movedTo && (
          <Badge variant="outline" className="shrink-0" title="Moves to this date after saving">
            → {formatDateCommon(movedTo)}
          </Badge>
        )}
      </Stack>

      {raw && (
        <Tooltip>
          <TooltipTrigger asChild>
            <Typography
              as="span"
              variant="muted"
              tabIndex={0}
              className="col-span-2 min-w-0 truncate font-mono text-xs md:min-w-12 md:flex-1"
              aria-label={`Source line: ${raw}`}
            >
              {raw}
            </Typography>
          </TooltipTrigger>
          <TooltipContent className="max-w-[min(40rem,calc(100vw-2rem))] break-all whitespace-pre-wrap font-mono">
            {raw}
          </TooltipContent>
        </Tooltip>
      )}

      <Stack
        orientation="horizontal"
        align="center"
        justify="end"
        gap={2}
        className="col-span-2 shrink-0 md:ml-auto"
      >
        {counterpartMissing && (
          <Tooltip>
            <TooltipTrigger asChild>
              <span role="img" aria-label="Category required">
                <AlertCircleIcon className="size-3.5 text-amber-500" />
              </span>
            </TooltipTrigger>
            <TooltipContent>Choose a category</TooltipContent>
          </Tooltip>
        )}
        <Stack orientation="horizontal" align="center" gap={0} className="gap-0.5">
          {actions}
        </Stack>
        <Stack orientation="horizontal" align="center" gap={1} className="shrink-0">
          <AmountLabel amount={source.amountFrom} />
          {showBothAmounts && (
            <>
              <ArrowRightIcon className="size-3 text-muted-foreground" />
              <AmountLabel amount={source.amountTo} />
            </>
          )}
        </Stack>
      </Stack>
    </div>
  )
}

function ImportDataRowKindIcon({ kind }: { kind: ImportDataRowKind }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <span
          role="img"
          className="flex size-5 shrink-0 items-center justify-center"
          aria-label={rowKindLabel[kind]}
        >
          {kind === 'linked' ? (
            <Link2Icon className="size-3.5 text-blue-500" />
          ) : kind === 'new' ? (
            <PlusIcon className="size-3.5 text-emerald-500" />
          ) : kind === 'hidden' ? (
            <EyeOffIcon className="size-3.5 text-muted-foreground" />
          ) : (
            <DatabaseIcon className="size-3.5 text-muted-foreground" />
          )}
        </span>
      </TooltipTrigger>
      <TooltipContent>{rowKindLabel[kind]}</TooltipContent>
    </Tooltip>
  )
}

/** Second line of an entry whose snapshot was rejected: the server text as is (D-32), Retry and Discard. */
function ImportDataRowError({ id, error }: { id: string; error?: string }) {
  const { retry, discard } = useImportDataEntryStore(
    useShallow((s) => ({ retry: s.retry, discard: s.discard })),
  )
  return (
    <Stack orientation="horizontal" align="center" gap={2} className="min-w-0 px-3 pb-2">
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

function EmptySlot() {
  return (
    <Stack
      orientation="horizontal"
      align="center"
      justify="center"
      className="min-h-12"
      aria-label="No matching row"
    >
      <Typography
        as="span"
        variant="muted"
        className="text-xs text-muted-foreground/35"
        aria-hidden="true"
      >
        —
      </Typography>
    </Stack>
  )
}

/** Left cell of a linked entry whose operation is not loaded in the window (D-16). */
function LinkedPlaceholder() {
  return (
    <Stack
      orientation="horizontal"
      align="center"
      gap={2}
      className="min-h-12 min-w-0 self-start rounded-md border border-dashed px-3 py-2"
    >
      <Link2Icon className="size-3.5 shrink-0 text-blue-500" />
      <Typography as="span" variant="muted" className="truncate text-xs">
        Linked to an operation that is not loaded
      </Typography>
    </Stack>
  )
}

function IconAction({
  label,
  disabled,
  onClick,
  children,
}: {
  label: string
  disabled?: boolean
  onClick: () => void
  children: React.ReactNode
}) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <Button
          variant="ghost"
          size="icon-xs"
          aria-label={label}
          disabled={disabled}
          className="text-muted-foreground [&_svg]:size-3.5"
          onClick={onClick}
        >
          {children}
        </Button>
      </TooltipTrigger>
      <TooltipContent>{label}</TooltipContent>
    </Tooltip>
  )
}

const rowKindLabel: Record<ImportDataRowKind, string> = {
  linked: 'Linked to an operation in the database',
  new: 'New from the file',
  hidden: 'Hidden: not added to the database',
  database: 'In the database',
}

const listRowClass: Record<ImportDataRowKind, string> = {
  linked: 'border-l-blue-500 bg-blue-500/5 dark:bg-blue-500/10',
  new: 'border-l-emerald-500 bg-emerald-500/5 dark:bg-emerald-500/10',
  // muted until hovered or focused, so the restore button stays readable
  hidden:
    'border-l-muted-foreground/30 bg-muted/20 opacity-50 hover:opacity-100 focus-within:opacity-100',
  database: 'border-l-transparent hover:bg-muted/30',
}

const entryCardClass: Record<ImportDataRowKind, string> = {
  linked: 'border-blue-500/20 border-l-blue-500 bg-blue-500/5 dark:bg-blue-500/10',
  new: 'border-emerald-500/20 border-l-emerald-500 bg-emerald-500/5 dark:bg-emerald-500/10',
  hidden:
    'border-l-muted-foreground/30 bg-muted/20 opacity-50 hover:opacity-100 focus-within:opacity-100',
  database: '',
}

// applied after the kind class: an error overrides its border and background (D-42)
const rowStatusClass: Record<ViewRow['status'], string> = {
  none: '',
  saving: 'opacity-60',
  error:
    'border-destructive/30 border-l-destructive bg-destructive/5 dark:border-l-destructive dark:bg-destructive/10',
}

function formatDayTitle(date: string): string {
  const day = parseISO(date)
  return format(day, isSameYear(day, new Date()) ? 'd MMMM, EEEE' : 'd MMMM yyyy, EEEE')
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
        {message ??
          (failed
            ? 'The import could not be processed.'
            : `Current stage: ${status.toLowerCase()}`)}
      </Typography>
    </Stack>
  )
}
