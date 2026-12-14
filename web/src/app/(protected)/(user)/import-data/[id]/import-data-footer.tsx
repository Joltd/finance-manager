import { Fragment, type ReactNode } from 'react'
import { AlertCircleIcon, CheckIcon, PencilIcon, RefreshCwIcon } from 'lucide-react'
import { useShallow } from 'zustand/react/shallow'
import { Flow } from '@/components/common/layout/flow'
import { Group } from '@/components/common/layout/group'
import { Stack } from '@/components/common/layout/stack'
import { AmountLabel } from '@/components/common/typography/amount-label'
import { Typography } from '@/components/common/typography/typography'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { ask } from '@/store/common/ask-dialog'
import { useImportDataEntryStore } from '@/store/import-data/import-data'
import type { SyncStatus } from '@/store/import-data/import-data-draft'
import { Amount, add, emptyAmount, isZero, subtract } from '@/types/common/amount'
import { ImportData, ImportDataTotal } from '@/types/import-data'
import { useImportDataActions } from './import-data-actions'

/**
 * Balance after import per currency: Expected (`balance + parsed`), Actual entered by the user and their
 * Difference (D-69…D-71), the sync status of the drafts and Commit. Commit is not available while some
 * snapshots are rejected, the sync is blocked, some entries need a category or there is nothing to commit
 * (D-67).
 */
export function ImportDataFooter({ id, importData }: { id: string; importData: ImportData }) {
  const { loading, committing, commit, saveActualBalance } = useImportDataActions()
  const { syncStatus, failedCount } = useImportDataEntryStore(
    useShallow((s) => ({ syncStatus: s.syncStatus, failedCount: Object.keys(s.failed).length })),
  )
  const blocked = syncStatus === 'blocked'
  // the counters come with the import, it is fetched again after every batch (D-08)
  const { totals, newCount, needCategoryCount } = importData
  const nothingToCommit = newCount - needCategoryCount <= 0

  const editActual = async (total: ImportDataTotal) => {
    const balance = await ask({
      type: 'amount',
      label: `Actual balance (${total.currency})`,
      initialValue: total.actual ?? emptyAmount(total.currency),
    })
    await saveActualBalance(id, balance)
  }

  return (
    <footer className="shrink-0">
      <Stack gap={2}>
        {blocked && <ImportDataSyncBlocked />}
        <Group
          title="Balance after import"
          endContent={
            blocked ? undefined : (
              <ImportDataSyncStatus syncStatus={syncStatus} failedCount={failedCount} />
            )
          }
        >
          <Flow align="end" gap={4} className="justify-between">
            {totals.length > 0 && (
              <div className="grid grid-cols-[repeat(3,auto)] items-center gap-x-6 gap-y-2">
                <ImportDataFooterLabel>Expected</ImportDataFooterLabel>
                <ImportDataFooterLabel>Actual</ImportDataFooterLabel>
                <ImportDataFooterLabel>Difference</ImportDataFooterLabel>
                {totals.map((total) => {
                  const expected = add(total.balance, total.parsed)
                  // the cells of a currency go straight into the grid, so the columns line up
                  return (
                    <Fragment key={total.currency}>
                      <AmountLabel amount={expected} />
                      <Stack orientation="horizontal" align="center" gap={1}>
                        <AmountLabel amount={total.actual} />
                        <Button
                          size="icon-xs"
                          variant="ghost"
                          aria-label={`Edit actual balance (${total.currency})`}
                          disabled={loading}
                          onClick={() => void editActual(total)}
                        >
                          <PencilIcon />
                        </Button>
                      </Stack>
                      <ImportDataDifference
                        difference={total.actual && subtract(total.actual, expected)}
                      />
                    </Fragment>
                  )
                })}
              </div>
            )}
            <Button
              size="sm"
              className="ml-auto"
              disabled={
                loading || blocked || failedCount > 0 || needCategoryCount > 0 || nothingToCommit
              }
              onClick={() => void commit(id)}
            >
              {committing ? <Spinner className="size-3.5" /> : <CheckIcon className="size-3.5" />}
              {committing ? 'Committing…' : 'Commit'}
            </Button>
          </Flow>
        </Group>
      </Stack>
    </footer>
  )
}

function ImportDataFooterLabel({ children }: { children: ReactNode }) {
  return (
    <Typography as="span" variant="muted" className="text-xs">
      {children}
    </Typography>
  )
}

/** `actual − expected`: a dash until the actual balance is entered, a check when they match (D-71). */
function ImportDataDifference({ difference }: { difference?: Amount }) {
  if (!difference) return <AmountLabel />
  if (isZero(difference)) {
    return (
      <Typography
        as="span"
        variant="muted"
        className="inline-flex items-center gap-1 text-xs text-green-600 dark:text-green-400"
      >
        <CheckIcon className="size-3.5" />
        Matches
      </Typography>
    )
  }
  // `balance` adds the sign, any mismatch is red
  return <AmountLabel amount={difference} variant="balance" className="text-destructive" />
}

/** Sync status of the drafts in the footer title line; `blocked` is shown by the banner (D-24). */
function ImportDataSyncStatus({
  syncStatus,
  failedCount,
}: {
  syncStatus: Exclude<SyncStatus, 'blocked'>
  failedCount: number
}) {
  const flush = useImportDataEntryStore((s) => s.flush)

  return (
    <Flow align="center" gap={3} className="shrink-0 text-xs">
      {(syncStatus === 'scheduled' || syncStatus === 'sending') && (
        <Typography as="span" variant="muted" className="inline-flex items-center gap-1.5 text-xs">
          <Spinner className="size-3.5" />
          Saving…
        </Typography>
      )}
      {syncStatus === 'retrying' && (
        <Typography as="span" variant="muted" className="inline-flex items-center gap-1.5 text-xs">
          No connection, retrying…
          {/* a blocked sync rejects the flush; the banner tells about it */}
          <Button size="xs" variant="ghost" onClick={() => void flush().catch(() => undefined)}>
            <RefreshCwIcon />
            Retry now
          </Button>
        </Typography>
      )}
      {failedCount > 0 && (
        <Typography
          as="span"
          variant="muted"
          className="inline-flex items-center gap-1.5 text-xs text-destructive"
        >
          <AlertCircleIcon className="size-3.5" />
          {failedCount === 1 ? '1 change not saved' : `${failedCount} changes not saved`}
        </Typography>
      )}
      {syncStatus === 'idle' && failedCount === 0 && (
        <Typography as="span" variant="muted" className="inline-flex items-center gap-1.5 text-xs">
          <CheckIcon className="size-3.5" />
          All changes saved
        </Typography>
      )}
    </Flow>
  )
}

/** The whole batch was rejected (D-24): nothing is sent any more, only a page reload helps. */
function ImportDataSyncBlocked() {
  return (
    <Flow
      align="center"
      gap={3}
      className="justify-between rounded-md border border-destructive/30 bg-destructive/5 px-3 py-2"
    >
      <Typography variant="muted" className="inline-flex items-start gap-2 text-destructive">
        <AlertCircleIcon className="mt-0.5 size-4 shrink-0" />
        Changes can&apos;t be saved: the server rejected them. Reload the page to continue.
      </Typography>
      <Button size="sm" variant="outline" onClick={() => window.location.reload()}>
        <RefreshCwIcon className="size-3.5" />
        Reload
      </Button>
    </Flow>
  )
}
