import { createMemoSelector } from '@/store/common/memo-selector'
import type { ImportDataEntryStore } from '@/store/import-data'
import type { ImportDataDrafts } from '@/store/import-data-draft'
import { ImportDataDay, ImportDataEntryData, ImportDataTotal } from '@/types/import-data'
import { Operation } from '@/types/operation'

export interface ViewDay {
  date: string
  valid: boolean
  totals: ImportDataTotal[]
  /** The day has unsaved or unreloaded changes: its totals are stale. */
  dirty: boolean
  rows: ViewRow[]
}

/** An entry with its linked operation, an entry alone or a free operation. */
export interface ViewRow {
  key: string
  /** Visible state of the entry. */
  entry?: ImportDataEntryData
  /** Linked or free operation. */
  operation?: Operation
  status: 'none' | 'saving' | 'error'
  error?: string
  /**
   * New date of the entry if it differs from the day of the group; for a free operation, its own date
   * when it is shown in another day (released by an unlink, it stays in the day of its entry until reload).
   */
  movedTo?: string
}

/**
 * Builds the visible list from the server days and the draft layers.
 *
 * The visible state of an entry is `pending ?? inFlight ?? failed ?? server` (D-05). Rows of a day: its
 * server entries in server order, each in its visible state with its linked operation (if loaded in the
 * window), then operations of the day that no visible entry references (`held`), including drafts of
 * entries outside the window. An entry whose visible date changed stays in its day with `movedTo` (D-07).
 * A day is `dirty` when one of its rows has a draft or a draft's visible date is the day's date.
 */
export function buildView(data: ImportDataDay[], drafts: ImportDataDrafts): ViewDay[] {
  const { pending, inFlight, failed, errors } = drafts
  const draftOf = (id: string): ImportDataEntryData | undefined =>
    pending[id] ?? inFlight[id] ?? failed[id]

  const opsById = new Map<string, Operation>()
  const held = new Set<string>()
  for (const day of data) {
    for (const operation of day.operations) if (operation.id) opsById.set(operation.id, operation)
    for (const entry of day.entries) {
      const visible = draftOf(entry.id) ?? entry
      if (visible.operationId) held.add(visible.operationId)
    }
  }

  // drafts of all entries, inside and outside the window: an in-window entry is already counted above
  // with the same visible state, so adding it again changes nothing
  const draftDates = new Set<string>()
  for (const id of new Set([
    ...Object.keys(pending),
    ...Object.keys(inFlight),
    ...Object.keys(failed),
  ])) {
    const visible = draftOf(id)!
    if (visible.operationId) held.add(visible.operationId)
    if (visible.date) draftDates.add(visible.date)
  }

  return data.map((day) => {
    const entryRows = day.entries.map((entry): ViewRow => {
      const visible = draftOf(entry.id) ?? entry
      const saving = entry.id in pending || entry.id in inFlight
      const error = !saving && entry.id in failed
      return {
        key: entry.id,
        entry: visible,
        operation: visible.operationId ? opsById.get(visible.operationId) : undefined,
        status: saving ? 'saving' : error ? 'error' : 'none',
        error: error ? errors[entry.id] : undefined,
        movedTo: visible.date && visible.date !== day.date ? visible.date : undefined,
      }
    })
    return {
      date: day.date,
      valid: day.valid,
      totals: day.totals,
      dirty: draftDates.has(day.date) || entryRows.some((row) => row.status !== 'none'),
      rows: [
        ...entryRows,
        // server operations always have an id; the type allows none because it also describes new operations
        ...day.operations
          .filter((operation) => !operation.id || !held.has(operation.id))
          .map((operation, index): ViewRow => ({
            key: operation.id ?? `${day.date}:${index}`,
            operation,
            status: 'none',
            movedTo: operation.date !== day.date ? operation.date : undefined,
          })),
      ],
    }
  })
}

export const selectImportDataView = createMemoSelector(
  (s: ImportDataEntryStore) => [s.data, s.pending, s.inFlight, s.failed, s.errors] as const,
  (data, pending, inFlight, failed, errors) =>
    buildView(data, { pending, inFlight, failed, errors }),
)
