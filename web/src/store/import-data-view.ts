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

/** Same shape as `ImportDataEntry` (`entry?` + `operation?`), so row components barely change. */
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

/** Builds the visible list from the server days. No drafts are applied yet. */
export function buildView(data: ImportDataDay[]): ViewDay[] {
  return data.map((day) => ({
    date: day.date,
    valid: day.valid,
    totals: day.totals,
    dirty: false,
    rows: day.entries.map((item, index) => ({
      key: item.entry?.id ?? item.operation?.id ?? `${day.date}:${index}`,
      entry: item.entry,
      operation: item.operation,
      status: 'none',
    })),
  }))
}

export const selectImportDataView = createMemoSelector(
  (s: ImportDataEntryStore) => [s.data] as const,
  (data) => buildView(data),
)
