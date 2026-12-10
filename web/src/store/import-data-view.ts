import { createMemoSelector } from '@/store/common/memo-selector'
import type { ImportDataEntryStore } from '@/store/import-data'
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
  /** New date of the entry if it differs from the day of the group. */
  movedTo?: string
}

/**
 * Builds the visible list from the server days by joining entries with operations of the whole window.
 * Rows of a day: its entries in server order, each with its linked operation (if loaded), then operations
 * of the day that no entry of the window references. No drafts are applied yet.
 */
export function buildView(data: ImportDataDay[]): ViewDay[] {
  const opsById = new Map<string, Operation>()
  const held = new Set<string>()
  for (const day of data) {
    for (const operation of day.operations) if (operation.id) opsById.set(operation.id, operation)
    for (const entry of day.entries) if (entry.operationId) held.add(entry.operationId)
  }

  return data.map((day) => ({
    date: day.date,
    valid: day.valid,
    totals: day.totals,
    dirty: false,
    rows: [
      ...day.entries.map((entry): ViewRow => ({
        key: entry.id,
        entry,
        operation: entry.operationId ? opsById.get(entry.operationId) : undefined,
        status: 'none',
      })),
      // server operations always have an id; the type allows none because it also describes new operations
      ...day.operations
        .filter((operation) => !operation.id || !held.has(operation.id))
        .map((operation, index): ViewRow => ({
          key: operation.id ?? `${day.date}:${index}`,
          operation,
          status: 'none',
        })),
    ],
  }))
}

export const selectImportDataView = createMemoSelector(
  (s: ImportDataEntryStore) => [s.data] as const,
  (data) => buildView(data),
)
