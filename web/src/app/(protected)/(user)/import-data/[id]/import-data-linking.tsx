'use client'

import { useEffect, useMemo } from 'react'
import { Link2Icon, XIcon } from 'lucide-react'
import { Flow } from '@/components/common/layout/flow'
import { AmountLabel } from '@/components/common/typography/amount-label'
import { Typography } from '@/components/common/typography/typography'
import { Button } from '@/components/ui/button'
import { formatDateCommon } from '@/lib/utils'
import {
  useImportDataEntryStore,
  useImportDataLinkingStore,
  useImportDataStore,
} from '@/store/import-data/import-data'
import { selectImportDataView, ViewDay } from '@/store/import-data/import-data-view'
import { ImportDataEntryData } from '@/types/import-data'
import { Operation } from '@/types/operation'

export interface ImportDataLinking {
  /** Visible state of the entry being linked; undefined when not linking. */
  entry?: ImportDataEntryData
  /** Free operations of the window the entry may be linked to (D-13, D-14, D-50). */
  candidates: ReadonlySet<string>
}

const noCandidates: ReadonlySet<string> = new Set()

type Sides = Pick<ImportDataEntryData, 'amountFrom' | 'accountFrom' | 'amountTo' | 'accountTo'>

/** Direction and currency of each side of the import account: money goes out of it or comes in. */
function importAccountMoves(item: Sides, accountId: string): string[] {
  const moves: string[] = []
  if (item.accountFrom?.id === accountId) {
    moves.push(`out:${item.amountFrom?.currency}`)
  }
  if (item.accountTo?.id === accountId) {
    moves.push(`in:${item.amountTo?.currency}`)
  }
  return moves
}

/**
 * Link candidate rule of the UI (D-50): the operation moves money of the import account in the same
 * direction and currency as the entry; date, type and amount may differ. Freeness and the window are
 * checked separately: only free operation rows of the view are offered (D-13, D-14).
 */
function isLinkCandidate(entry: Sides, operation: Operation, accountId: string): boolean {
  const entryMoves = importAccountMoves(entry, accountId)
  return importAccountMoves(operation, accountId).some((move) => entryMoves.includes(move))
}

/**
 * The entry being linked in its visible state and its candidate operations.
 * @param entryId the entry of the linking mode (`useImportDataLinkingStore`)
 * @param days the view (`selectImportDataView`)
 * @param accountId the import account
 */
export function useImportDataLinking(
  entryId: string | undefined,
  days: ViewDay[],
  accountId: string | undefined,
): ImportDataLinking {
  return useMemo(() => {
    if (!entryId || !accountId) {
      return { candidates: noCandidates }
    }
    const rows = days.flatMap((day) => day.rows)
    const entry = rows.find((row) => row.entry?.id === entryId)?.entry
    // an entry that is linked already or left the window is not linked any more
    if (!entry || entry.operationId) {
      return { candidates: noCandidates }
    }
    const candidates = new Set(
      rows.flatMap(({ entry: rowEntry, operation }) =>
        !rowEntry && operation?.id && isLinkCandidate(entry, operation, accountId)
          ? [operation.id]
          : [],
      ),
    )
    return { entry, candidates }
  }, [entryId, accountId, days])
}

/** Banner of the linking mode between the header and the list; Esc or Cancel ends the mode. */
export function ImportDataLinkingBanner() {
  const { entryId, cancel } = useImportDataLinkingStore()
  const days = useImportDataEntryStore(selectImportDataView)
  const accountId = useImportDataStore((s) => s.data?.account.id)
  const { entry, candidates } = useImportDataLinking(entryId, days, accountId)

  useEffect(() => {
    if (entryId && !entry) cancel()
  }, [entryId, entry, cancel])

  useEffect(() => {
    if (!entry) {
      return
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        cancel()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [entry, cancel])

  if (!entry) {
    return null
  }

  return (
    <Flow
      align="center"
      gap={2}
      className="shrink-0 justify-between rounded-md border border-blue-500/25 bg-blue-500/5 px-3 py-2"
      role="status"
    >
      <Flow align="center" gap={2}>
        <Link2Icon className="size-3.5 text-blue-500" />
        <Typography as="span" variant="small" className="text-xs">
          {candidates.size > 0
            ? 'Select an operation to link'
            : 'No operations to link in the loaded dates'}
        </Typography>
        <AmountLabel amount={entry.amountFrom ?? entry.amountTo} />
        {entry.date && (
          <Typography as="span" variant="muted" className="text-xs">
            {formatDateCommon(entry.date)}
          </Typography>
        )}
      </Flow>
      <Button variant="ghost" size="xs" onClick={cancel}>
        <XIcon />
        Cancel
      </Button>
    </Flow>
  )
}
