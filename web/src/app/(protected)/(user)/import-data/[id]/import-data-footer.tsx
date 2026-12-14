import { AlertCircleIcon, CheckIcon, RefreshCwIcon } from 'lucide-react'
import { useShallow } from 'zustand/react/shallow'
import { Flow } from '@/components/common/layout/flow'
import { Group } from '@/components/common/layout/group'
import { Stack } from '@/components/common/layout/stack'
import { Typography } from '@/components/common/typography/typography'
import { Button } from '@/components/ui/button'
import { Spinner } from '@/components/ui/spinner'
import { useImportDataEntryStore } from '@/store/import-data/import-data'
import type { SyncStatus } from '@/store/import-data/import-data-draft'
import { add } from '@/types/common/amount'
import { ImportDataTotal } from '@/types/import-data'
import { useImportDataActions } from './import-data-actions'
import { ImportDataAmountList } from './import-data-amounts'

/**
 * Expected balance after import (`balance + parsed` per currency), the sync status of the drafts and
 * Commit. Commit is not available while some snapshots are rejected or the sync is blocked. Actual
 * balance and Difference need backend data (stage 11, D-43).
 */
export function ImportDataFooter({ id, totals }: { id: string; totals: ImportDataTotal[] }) {
  const { loading, committing, commit } = useImportDataActions()
  const { syncStatus, failedCount } = useImportDataEntryStore(
    useShallow((s) => ({ syncStatus: s.syncStatus, failedCount: Object.keys(s.failed).length })),
  )
  const blocked = syncStatus === 'blocked'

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
            <Stack gap={2} className="min-w-0">
              <Typography as="span" variant="muted" className="text-xs">
                Expected
              </Typography>
              <ImportDataAmountList
                amounts={totals.map((total) => add(total.balance, total.parsed))}
              />
            </Stack>
            <Button
              size="sm"
              className="ml-auto"
              disabled={loading || blocked || failedCount > 0}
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
