import { StateCreator } from 'zustand'
import { isAxiosError } from 'axios'
import { importDataUrls } from '@/api/import-data'
import { apiRequest } from '@/lib/api'
import type { ExclusiveQueue } from '@/store/common/exclusive-queue'
import { createMemoSelector } from '@/store/common/memo-selector'
import type { ImportDataEntryStore } from '@/store/import-data'
import { selectImportDataView } from '@/store/import-data-view'
import { ImportDataEntryBatchResult, ImportDataEntryData } from '@/types/import-data'

// D-04
const DEBOUNCE_MS = 1_000
const MAX_WAIT_MS = 5_000
const RETRY_MIN_MS = 2_000
const RETRY_MAX_MS = 30_000
const BATCH_SIZE = 50

/**
 * - `idle` — nothing to send;
 * - `scheduled` — `pending` waits for the debounce timer;
 * - `sending` — a batch is being sent or the window reloaded after it;
 * - `retrying` — the last attempt failed (network, timeout, 5xx, failed reload), waiting for the backoff timer;
 * - `blocked` — the whole request was rejected with 4xx; drafts stay in `pending`, nothing is sent until
 *   the import changes or the page is reloaded (D-24).
 */
export type SyncStatus = 'idle' | 'scheduled' | 'sending' | 'retrying' | 'blocked'

/** What the draft slice needs from the page store module (D-37). */
export interface ImportDataDraftDeps {
  /** Page queue: each batch cycle (send, reload, clear `inFlight`) is one task (D-09). */
  queue: ExclusiveQueue
  /** Refetches the import (header totals, validity) after a batch (D-08). */
  reloadImport: () => Promise<void>
}

/** Outcome of one batch cycle. */
type CycleResult = 'sent' | 'retry' | 'blocked' | 'stale'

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
 * `pending` is sent in batches by `flush`, scheduled by `stage`.
 */
export interface ImportDataDraftSlice extends ImportDataDrafts {
  syncStatus: SyncStatus
  /**
   * Stages full entry snapshots built from the visible state. A snapshot without `date` or `type` is
   * ignored. A snapshot equal to `inFlight ?? server` cancels the entry's draft; otherwise it becomes
   * the entry's `pending` snapshot. When idle, (re)starts the debounce (1 s, at most 5 s from the
   * first edit) that calls `flush`.
   */
  stage: (entries: ImportDataEntryData[]) => void
  /**
   * Sends `pending` now, in batches of up to 50, each batch in its own task of the page queue:
   * send, then reload the window and the import, then clear `inFlight` (D-08). Repeats while
   * `pending` is not empty, retrying failed attempts with backoff. Resolves when `pending` and
   * `inFlight` are empty, or when the import changes; rejects when the sync is `blocked`.
   * A call while a flush is running returns its promise and cuts its backoff wait short (D-39).
   */
  flush: () => Promise<void>
  /**
   * Runs an action that needs all drafts on the server, such as commit (D-09): waits for `flush`
   * (rejects when the sync is blocked), refuses when some snapshots were rejected or new edits came in
   * meanwhile, then runs the action as a task of the page queue and, after it succeeds, reloads the
   * window and the import with GET in the same task (D-20). Edits staged while the action runs are
   * sent after it.
   */
  barrier: <T>(action: () => Promise<T>) => Promise<T>
  /** Stages the failed snapshot of the entry again. */
  retry: (id: string) => void
  /** Drops the failed snapshot of the entry: the server value becomes visible. */
  discard: (id: string) => void
  /**
   * Stages the visible state of an unlinked entry with `operationId` (D-10). Does nothing unless the
   * operation is free in the visible state and loaded in the window (D-13, D-14). The same snapshot
   * clears `hidden` (D-15).
   */
  link: (entryId: string, operationId: string) => void
  /** Stages the visible state of each linked entry of `ids` without `operationId` (D-10). */
  unlink: (ids: string[]) => void
  /** Stages the visible state of each unlinked visible entry of `ids` with `hidden: true` (D-10, D-15). */
  hide: (ids: string[]) => void
  /** Stages the visible state of each hidden entry of `ids` with `hidden: false` (D-10). */
  unhide: (ids: string[]) => void
  /**
   * Clears all layers, cancels the timers and forgets the running flush. Called by the page right
   * after the seek reset when the import changes: the reset bumps `version`, the generation that
   * makes tasks and responses of the old import change nothing (D-28, D-29).
   */
  resetDrafts: () => void
}

const emptyDrafts = (): ImportDataDrafts => ({ pending: {}, inFlight: {}, failed: {}, errors: {} })

export const createImportDataDraftSlice =
  ({
    queue,
    reloadImport,
  }: ImportDataDraftDeps): StateCreator<ImportDataEntryStore, [], [], ImportDataDraftSlice> =>
  (set, get) => {
    // Scheduler state: per store instance, never rendered.
    let debounceTimer: ReturnType<typeof setTimeout> | undefined
    let firstEditAt: number | undefined
    let retryDelay = RETRY_MIN_MS
    /** Ends the current backoff wait early. */
    let wakeUp: (() => void) | undefined
    /** The running flush; reused by `flush` calls while it runs. */
    let flushing: Promise<void> | undefined

    const clearDebounce = () => {
      clearTimeout(debounceTimer)
      debounceTimer = undefined
      firstEditAt = undefined
    }

    /** (Re)starts the debounce, capped by maxWait from the first edit of this round (D-04). */
    const schedule = () => {
      const now = Date.now()
      firstEditAt ??= now
      clearTimeout(debounceTimer)
      const delay = Math.max(0, Math.min(DEBOUNCE_MS, firstEditAt + MAX_WAIT_MS - now))
      // a blocked sync rejects the flush; the status already tells about it
      debounceTimer = setTimeout(
        () =>
          void get()
            .flush()
            .catch(() => undefined),
        delay,
      )
      if (get().syncStatus !== 'scheduled') set({ syncStatus: 'scheduled' })
    }

    const wait = (ms: number) =>
      new Promise<void>((resolve) => {
        const done = () => {
          clearTimeout(timer)
          if (wakeUp === done) wakeUp = undefined
          resolve()
        }
        const timer = setTimeout(done, ms)
        wakeUp = done
      })

    /** Moves `ids` from `inFlight` back under `pending`; a newer pending snapshot wins. */
    const returnToPending = (ids: string[]) => {
      const { pending, inFlight } = get()
      set({ pending: { ...pick(inFlight, ids), ...pending }, inFlight: omit(inFlight, ids) })
    }

    /**
     * Reloads the window dates ∪ `dates` with `load`, then the import (D-08). Stops after `load` when
     * the import changed meanwhile.
     */
    const reload = async (generation: number, dates: string[] = []) => {
      const all = new Set(get().data.map((day) => day.date))
      for (const date of dates) all.add(date)
      await get().load(Array.from(all))
      if (get().version !== generation) return
      await reloadImport()
    }

    /**
     * One batch cycle, run as a task of the page queue: reads `pending` when it starts, sends up to 50
     * snapshots, applies per-entry errors, reloads the window and the import, clears `inFlight`.
     * Checks the generation before every `set` (the queue rule for tasks with captured data).
     */
    const sendBatch = async (generation: number): Promise<CycleResult> => {
      const state = get()
      if (state.version !== generation) return 'stale'
      const id = state.pathParams?.id
      const batch = Object.values(state.pending).slice(0, BATCH_SIZE)
      if (batch.length === 0) return 'sent'
      if (!id) {
        set({ syncStatus: 'blocked' })
        return 'blocked'
      }
      const ids = batch.map((entry) => entry.id)
      set({
        pending: omit(state.pending, ids),
        inFlight: { ...state.inFlight, ...pick(state.pending, ids) },
      })

      let errors: Record<string, string>
      try {
        const result = await apiRequest<ImportDataEntryBatchResult>({
          path: importDataUrls.entryBatch,
          method: 'POST',
          pathParams: { id },
          body: batch,
        })
        errors = result.errors ?? {}
      } catch (err) {
        if (get().version !== generation) return 'stale'
        returnToPending(ids)
        // 401 is handled by the axios interceptor (redirect to login); drafts are lost (D-03)
        const retry = isTransientError(err)
        set({ syncStatus: retry ? 'retrying' : 'blocked' })
        return retry ? 'retry' : 'blocked'
      }
      if (get().version !== generation) return 'stale'

      // per-entry errors: to `failed`, unless a newer pending snapshot exists (D-06)
      const rejected = ids.filter((entryId) => entryId in errors)
      if (rejected.length > 0) {
        const { pending, inFlight, failed: failedLayer, errors: errorLayer } = get()
        const failed = { ...failedLayer }
        const nextErrors = { ...errorLayer }
        for (const entryId of rejected) {
          if (entryId in pending) continue
          failed[entryId] = inFlight[entryId]
          nextErrors[entryId] = errors[entryId]
        }
        set({ inFlight: omit(inFlight, rejected), failed, errors: nextErrors })
      }

      const accepted = batch.filter((entry) => !(entry.id in errors))
      if (accepted.length === 0) return 'sent'
      const acceptedIds = accepted.map((entry) => entry.id)

      // reload (D-08): window dates ∪ new dates of the accepted entries, then the import, then clear inFlight
      try {
        await reload(
          generation,
          accepted.flatMap((entry) => (entry.date ? [entry.date] : [])),
        )
      } catch {
        if (get().version !== generation) return 'stale'
        // full snapshots are safe to send again (D-01, D-38)
        returnToPending(acceptedIds)
        set({ syncStatus: 'retrying' })
        return 'retry'
      }
      if (get().version !== generation) return 'stale'
      set({ inFlight: omit(get().inFlight, acceptedIds) })
      return 'sent'
    }

    const runFlush = async (): Promise<void> => {
      const generation = get().version
      for (;;) {
        if (get().version !== generation) return
        const { pending, syncStatus } = get()
        if (syncStatus === 'blocked') throw new Error('Import entries sync is blocked')
        if (isEmpty(pending)) {
          retryDelay = RETRY_MIN_MS
          set({ syncStatus: 'idle' })
          return
        }
        set({ syncStatus: 'sending' })
        const result = await queue.run(() => sendBatch(generation))
        if (result === 'stale') return
        if (result === 'blocked') throw new Error('Import entries sync is blocked')
        if (result === 'retry') {
          await wait(retryDelay)
          retryDelay = Math.min(retryDelay * 2, RETRY_MAX_MS)
        } else {
          retryDelay = RETRY_MIN_MS
        }
      }
    }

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
      syncStatus: 'idle',

      stage: (entries) => {
        const changed = applySnapshots(entries)
        if (Object.keys(changed).length === 0) return
        set(changed)
        // sending: the running flush takes the new pending right after its batch; retrying: it goes with
        // the next attempt; blocked: it stays in pending (D-24, D-39)
        const { pending, syncStatus } = get()
        if (syncStatus !== 'idle' && syncStatus !== 'scheduled') return
        if (!isEmpty(pending)) {
          schedule()
        } else if (syncStatus === 'scheduled') {
          // the edits cancelled themselves
          clearDebounce()
          set({ syncStatus: 'idle' })
        }
      },

      flush: () => {
        clearDebounce()
        if (flushing) {
          wakeUp?.()
          return flushing
        }
        const current = runFlush().finally(() => {
          if (flushing === current) flushing = undefined
        })
        flushing = current
        return current
      },

      barrier: async (action) => {
        await get().flush()
        return queue.run(async () => {
          const { version: generation, pending, inFlight, failed } = get()
          if (!isEmpty(failed)) throw new Error('Some changes are not saved')
          // edits staged after the flush ended: their flush waits behind this task
          if (!isEmpty(pending) || !isEmpty(inFlight)) {
            throw new Error('Changes are still being saved, try again')
          }
          const result = await action()
          if (get().version === generation) await reload(generation)
          return result
        })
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

      link: (entryId, operationId) => {
        const rows = selectImportDataView(get()).flatMap((day) => day.rows)
        const entry = rows.find((row) => row.entry?.id === entryId)?.entry
        // a row with an operation and no entry is a free operation of the window (D-13, D-14)
        const free = rows.some((row) => !row.entry && row.operation?.id === operationId)
        if (!entry || entry.operationId || !free) return
        get().stage([{ ...entry, operationId, hidden: false }])
      },

      unlink: (ids) => {
        const wanted = new Set(ids)
        const entries = selectImportDataView(get())
          .flatMap((day) => day.rows)
          .flatMap(({ entry }) =>
            entry?.operationId && wanted.has(entry.id)
              ? [{ ...entry, operationId: undefined }]
              : [],
          )
        if (entries.length > 0) get().stage(entries)
      },

      hide: (ids) => {
        const wanted = new Set(ids)
        // a linked entry is never hidden (D-15)
        const entries = selectImportDataView(get())
          .flatMap((day) => day.rows)
          .flatMap(({ entry }) =>
            entry && !entry.operationId && !entry.hidden && wanted.has(entry.id)
              ? [{ ...entry, hidden: true }]
              : [],
          )
        if (entries.length > 0) get().stage(entries)
      },

      unhide: (ids) => {
        const wanted = new Set(ids)
        const entries = selectImportDataView(get())
          .flatMap((day) => day.rows)
          .flatMap(({ entry }) =>
            entry?.hidden && wanted.has(entry.id) ? [{ ...entry, hidden: false }] : [],
          )
        if (entries.length > 0) get().stage(entries)
      },

      resetDrafts: () => {
        clearDebounce()
        // the old flush wakes up, sees the new generation and ends
        wakeUp?.()
        flushing = undefined
        retryDelay = RETRY_MIN_MS
        set({ ...emptyDrafts(), syncStatus: 'idle' })
      },
    }
  }

/** Network error, timeout, 5xx, 408 or 429: worth retrying. Other failures block the sync (D-24). */
function isTransientError(err: unknown): boolean {
  if (!isAxiosError(err)) return false
  const status = err.response?.status
  return status === undefined || status >= 500 || status === 408 || status === 429
}

function isEmpty(record: Record<string, unknown>): boolean {
  return Object.keys(record).length === 0
}

function pick<T>(record: Record<string, T>, keys: string[]): Record<string, T> {
  const result: Record<string, T> = {}
  for (const key of keys) if (key in record) result[key] = record[key]
  return result
}

function omit<T>(record: Record<string, T>, keys: string[]): Record<string, T> {
  if (!keys.some((key) => key in record)) return record
  const rest = { ...record }
  for (const key of keys) delete rest[key]
  return rest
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
