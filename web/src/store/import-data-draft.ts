import { StateCreator } from 'zustand'
import { createMemoSelector } from '@/store/common/memo-selector'
import type { ImportDataEntryStore } from '@/store/import-data'
import { ImportDataEntryData } from '@/types/import-data'

/** Entry snapshots by entry id. */
export type DraftLayer = Record<string, ImportDataEntryData>

/** Draft layers and per-entry errors: the inputs `buildView` overlays on the server data. */
export interface ImportDataDrafts {
  /** Snapshots not sent yet. */
  pending: DraftLayer
  /** Snapshots of the batch being sent or accepted but not reloaded yet. */
  inFlight: DraftLayer
  /** Snapshots rejected by the server; never overlap `pending` and `inFlight`. */
  failed: DraftLayer
  /** Server error text of each `failed` snapshot (D-16, D-32). */
  errors: Record<string, string>
}

/**
 * Draft layers of import entries (D-05): server < failed < inFlight < pending, the top one is visible.
 * Sending (scheduler, flush) comes in stage 5.
 */
export interface ImportDataDraftSlice extends ImportDataDrafts {
  /**
   * Stages full entry snapshots built from the visible state. A snapshot without `date` or `type` is
   * ignored. A snapshot equal to `inFlight ?? server` cancels the entry's draft; otherwise it becomes
   * the entry's `pending` snapshot.
   */
  stage: (entries: ImportDataEntryData[]) => void
  /** Stages the failed snapshot of the entry again. */
  retry: (id: string) => void
  /** Drops the failed snapshot of the entry: the server value becomes visible. */
  discard: (id: string) => void
  /** Clears all layers. Called by the page next to the seek reset when the import changes (D-28, D-29). */
  resetDrafts: () => void
}

const emptyDrafts = (): ImportDataDrafts => ({ pending: {}, inFlight: {}, failed: {}, errors: {} })

export const createImportDataDraftSlice: StateCreator<
  ImportDataEntryStore,
  [],
  [],
  ImportDataDraftSlice
> = (set, get) => {
  /** Applies snapshots to the layers; returns the changed layers only, so unchanged ones keep their reference. */
  const applySnapshots = (entries: ImportDataEntryData[]): Partial<ImportDataDrafts> => {
    const state = get()
    const server = selectServerEntries(state)
    let pending = state.pending
    let failed = state.failed
    let errors = state.errors

    for (const entry of entries) {
      if (!entry.date || !entry.type) continue
      // an entry outside the window has no server value: only inFlight can cancel its draft
      const base = state.inFlight[entry.id] ?? server.get(entry.id)
      if (!(base && isSameValue(entry, base))) {
        pending = { ...pending, [entry.id]: entry }
      } else if (entry.id in pending) {
        pending = without(pending, entry.id)
      }
      // the latest edit wins over a rejected one, also when it returns to the server value (D-35)
      if (entry.id in failed) failed = without(failed, entry.id)
      if (entry.id in errors) errors = without(errors, entry.id)
    }

    const changed: Partial<ImportDataDrafts> = {}
    if (pending !== state.pending) changed.pending = pending
    if (failed !== state.failed) changed.failed = failed
    if (errors !== state.errors) changed.errors = errors
    return changed
  }

  return {
    ...emptyDrafts(),

    stage: (entries) => {
      const changed = applySnapshots(entries)
      if (Object.keys(changed).length === 0) return
      set(changed)
      // stage 5: (re)schedule the batch here (debounce 1 s, maxWait 5 s, D-04) when `pending` is not empty
    },

    retry: (id) => {
      const snapshot = get().failed[id]
      if (snapshot) get().stage([snapshot])
    },

    discard: (id) => {
      const { failed, errors } = get()
      if (!(id in failed) && !(id in errors)) return
      set({ failed: without(failed, id), errors: without(errors, id) })
    },

    resetDrafts: () => set(emptyDrafts()),
  }
}

/** Server entries of all loaded days by id. */
const selectServerEntries = createMemoSelector(
  (s: ImportDataEntryStore) => [s.data] as const,
  (data) => {
    const entries = new Map<string, ImportDataEntryData>()
    for (const day of data) for (const entry of day.entries) entries.set(entry.id, entry)
    return entries
  },
)

function without<T>(record: Record<string, T>, key: string): Record<string, T> {
  if (!(key in record)) return record
  const rest = { ...record }
  delete rest[key]
  return rest
}

/**
 * Deep equality of snapshot values where `null`, `undefined` and a missing key are the same value:
 * the server sends absent fields as `null`, the frontend leaves them out (D-35).
 */
function isSameValue(a: unknown, b: unknown): boolean {
  if (a == null || b == null) return a == null && b == null
  if (Object.is(a, b)) return true
  if (Array.isArray(a) || Array.isArray(b)) {
    return (
      Array.isArray(a) &&
      Array.isArray(b) &&
      a.length === b.length &&
      a.every((value, index) => isSameValue(value, b[index]))
    )
  }
  if (typeof a !== 'object' || typeof b !== 'object') return false
  const left = a as Record<string, unknown>
  const right = b as Record<string, unknown>
  const keys = new Set([...Object.keys(left), ...Object.keys(right)])
  for (const key of keys) if (!isSameValue(left[key], right[key])) return false
  return true
}
