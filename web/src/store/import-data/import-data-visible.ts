// Visible state of the entries of the window and the operations they hold (D-05, D-14). Pure functions
// shared by `buildView` and the draft slice actions, so the draft slice does not depend on the view (D-63).

import type { ImportDataDrafts } from '@/store/import-data/import-data-draft'
import { ImportDataDay, ImportDataEntryData } from '@/types/import-data'

/** Draft layers that make up the visible state of an entry. */
export type VisibleLayers = Pick<ImportDataDrafts, 'pending' | 'inFlight' | 'failed'>

/** The top draft layer of an entry: `pending ?? inFlight ?? failed`, without the server state. */
export function draftOf(drafts: VisibleLayers, id: string): ImportDataEntryData | undefined {
  return drafts.pending[id] ?? drafts.inFlight[id] ?? drafts.failed[id]
}

/**
 * Visible state of every entry of the window, in server order. Drafts of entries outside the window
 * are not included.
 */
export function visibleEntries(
  data: ImportDataDay[],
  drafts: VisibleLayers,
): ImportDataEntryData[] {
  return data.flatMap((day) => day.entries.map((entry) => draftOf(drafts, entry.id) ?? entry))
}

/** Visible state of an entry of the window; `undefined` for an entry outside the window. */
export function visibleEntry(
  data: ImportDataDay[],
  drafts: VisibleLayers,
  id: string,
): ImportDataEntryData | undefined {
  for (const day of data) {
    const entry = day.entries.find((entry) => entry.id === id)
    if (entry) return draftOf(drafts, id) ?? entry
  }
  return undefined
}

/**
 * Operations referenced by the visible state of any entry: the entries of the window and the drafts of all
 * entries, inside and outside the window (an in-window entry is counted twice with the same visible state).
 */
export function heldOperationIds(data: ImportDataDay[], drafts: VisibleLayers): Set<string> {
  const held = new Set<string>()
  for (const entry of visibleEntries(data, drafts)) {
    if (entry.operationId) held.add(entry.operationId)
  }
  for (const layer of [drafts.pending, drafts.inFlight, drafts.failed]) {
    for (const id of Object.keys(layer)) {
      const operationId = draftOf(drafts, id)?.operationId
      if (operationId) held.add(operationId)
    }
  }
  return held
}

/** A free operation (D-13, D-14): loaded in the window and held by no visible entry. */
export function isFreeOperation(
  data: ImportDataDay[],
  drafts: VisibleLayers,
  operationId: string,
): boolean {
  return (
    data.some((day) => day.operations.some((operation) => operation.id === operationId)) &&
    !heldOperationIds(data, drafts).has(operationId)
  )
}
