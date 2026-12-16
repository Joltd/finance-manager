import { StateCreator } from 'zustand'
import { isAxiosError } from 'axios'
import { importDataUrls } from '@/api/import-data'
import { apiRequest } from '@/lib/api'
import type { ExclusiveQueue } from '@/store/common/exclusive-queue'
import { createMemoSelector } from '@/store/common/memo-selector'
import type { ImportDataEntryStore } from '@/store/import-data/import-data'
import {
  isFreeOperation,
  visibleEntries,
  visibleEntry,
} from '@/store/import-data/import-data-visible'
import {
  ImportDataEntryBatchResult,
  ImportDataEntryData,
  SuggestionSource,
} from '@/types/import-data'

// D-04
const DEBOUNCE_MS = 1_000
const MAX_WAIT_MS = 5_000
const RETRY_MIN_MS = 2_000
const RETRY_MAX_MS = 30_000
const BATCH_SIZE = 50

export type SyncStatus = 'idle' | 'scheduled' | 'sending' | 'retrying' | 'blocked'

export interface ImportDataDraftDeps {
  queue: ExclusiveQueue
  reloadImport: () => Promise<void>
}

type CycleResult = 'sent' | 'retry' | 'blocked' | 'stale'

export type DraftLayer = Record<string, ImportDataEntryData>

export interface ImportDataDrafts {
  pending: DraftLayer
  inFlight: DraftLayer
  failed: DraftLayer
  errors: Record<string, string>
}

export interface ImportDataDraftSlice extends ImportDataDrafts {
  syncStatus: SyncStatus
  stage: (entries: ImportDataEntryData[]) => void
  flush: () => Promise<void>
  barrier: <T>(action: () => Promise<T>) => Promise<T>
  retry: (id: string) => void
  discard: (id: string) => void
  link: (entryId: string, operationId: string) => void
  unlink: (ids: string[]) => void
  hide: (ids: string[]) => void
  unhide: (ids: string[]) => void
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
    let wakeUp: (() => void) | undefined
    let flushing: Promise<void> | undefined

    const clearDebounce = () => {
      clearTimeout(debounceTimer)
      debounceTimer = undefined
      firstEditAt = undefined
    }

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

    const returnToPending = (ids: string[]) => {
      const { pending, inFlight } = get()
      set({ pending: { ...pick(inFlight, ids), ...pending }, inFlight: omit(inFlight, ids) })
    }

    // C-32: a draft that kept the category the server had takes the category the same-import propagation
    // gave or took on the server, so its full snapshot does not send the old category back as a manual choice
    const rebaseDrafts = (before: Map<string, ImportDataEntryData>) => {
      const state = get()
      const after = selectServerEntries(state)
      const rebase = (layer: DraftLayer, dropSame: boolean): DraftLayer => {
        let result = layer
        for (const [id, draft] of Object.entries(layer)) {
          const server = after.get(id)
          const rebased = withPropagated(draft, before.get(id), server)
          if (rebased === draft) continue
          result =
            dropSame && isSameValue(rebased, server)
              ? without(result, id)
              : { ...result, [id]: rebased }
        }
        return result
      }
      const pending = rebase(state.pending, true)
      const failed = rebase(state.failed, false)
      if (pending !== state.pending || failed !== state.failed) set({ pending, failed })
    }

    const reload = async (generation: number, dates: string[] = []) => {
      const all = new Set(get().data.map((day) => day.date))
      for (const date of dates) all.add(date)
      const before = selectServerEntries(get())
      await get().load(Array.from(all))
      if (get().version !== generation) return
      rebaseDrafts(before)
      await reloadImport()
    }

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
          body: batch.map(toBatchEntry),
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

    const applySnapshots = (entries: ImportDataEntryData[]): Partial<ImportDataDrafts> => {
      const state = get()
      const server = selectServerEntries(state)
      let pending = state.pending
      let failed = state.failed
      let errors = state.errors

      for (const staged of entries) {
        if (!staged.date || !staged.type) continue
        // an entry outside the window has no server value: only inFlight can cancel its draft
        const base = state.inFlight[staged.id] ?? server.get(staged.id)
        const entry = withAutoAssign(staged, base)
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
        const state = get()
        const entry = visibleEntry(state.data, state, entryId)
        if (!entry || entry.operationId || !isFreeOperation(state.data, state, operationId)) return
        get().stage([{ ...entry, operationId, hidden: false }])
      },

      unlink: (ids) => {
        const wanted = new Set(ids)
        const entries = visibleEntries(get().data, get()).flatMap((entry) =>
          entry.operationId && wanted.has(entry.id) ? [{ ...entry, operationId: undefined }] : [],
        )
        if (entries.length > 0) get().stage(entries)
      },

      hide: (ids) => {
        const wanted = new Set(ids)
        // a linked entry is never hidden (D-15)
        const entries = visibleEntries(get().data, get()).flatMap((entry) =>
          !entry.operationId && !entry.hidden && wanted.has(entry.id)
            ? [{ ...entry, hidden: true }]
            : [],
        )
        if (entries.length > 0) get().stage(entries)
      },

      unhide: (ids) => {
        const wanted = new Set(ids)
        const entries = visibleEntries(get().data, get()).flatMap((entry) =>
          entry.hidden && wanted.has(entry.id) ? [{ ...entry, hidden: false }] : [],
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

function withAutoAssign(
  entry: ImportDataEntryData,
  base: ImportDataEntryData | undefined,
): ImportDataEntryData {
  if (!base) return entry
  const same = sameCounterpart(entry, base)
  const autoAssignSource = same ? base.autoAssignSource : undefined
  const autoAssignReason = same ? base.autoAssignReason : undefined
  if (entry.autoAssignSource === autoAssignSource && entry.autoAssignReason === autoAssignReason) {
    return entry
  }
  return { ...entry, autoAssignSource, autoAssignReason }
}

/** The counter account is defined by the type and both accounts (C-20). */
function sameCounterpart(a: ImportDataEntryData, b: ImportDataEntryData): boolean {
  return (
    a.type === b.type &&
    a.accountFrom?.id === b.accountFrom?.id &&
    a.accountTo?.id === b.accountTo?.id
  )
}

/**
 * The draft with the category the same-import propagation set or cleared on the server between [old] and [now]
 * (C-32); unchanged when the draft changed the category itself or the server change is not a propagation.
 */
function withPropagated(
  draft: ImportDataEntryData,
  old: ImportDataEntryData | undefined,
  now: ImportDataEntryData | undefined,
): ImportDataEntryData {
  if (!old || !now || now.type !== old.type || sameCounterpart(old, now)) return draft
  const propagated =
    now.autoAssignSource === SuggestionSource.SAME_IMPORT ||
    (old.autoAssignSource === SuggestionSource.SAME_IMPORT && !now.autoAssignSource)
  if (!propagated || !sameCounterpart(draft, old)) return draft
  return {
    ...draft,
    accountFrom: now.accountFrom,
    accountTo: now.accountTo,
    autoAssignSource: now.autoAssignSource,
    autoAssignReason: now.autoAssignReason,
  }
}

function toBatchEntry(entry: ImportDataEntryData): ImportDataEntryData {
  // eslint-disable-next-line @typescript-eslint/no-unused-vars -- left out of the request
  const { autoAssignSource, autoAssignReason, ...rest } = entry
  return rest
}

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
