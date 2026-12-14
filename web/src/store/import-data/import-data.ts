import { create, StateCreator } from 'zustand'
import { createExclusiveQueue } from '@/store/common/exclusive-queue'
import { createFetchStore } from '@/store/common/fetch'
import { createSeekSlice, SeekSlice } from '@/store/common/seek'
import {
  createImportDataDraftSlice,
  ImportDataDraftSlice,
} from '@/store/import-data/import-data-draft'
import { importDataUrls } from '@/api/import-data'
import { ImportData, ImportDataDay } from '@/types/import-data'
import { Reference } from '@/types/common/reference'

export const useImportDataListStore = createFetchStore<Reference[]>(importDataUrls.root)

export const useImportDataStore = createFetchStore<ImportData, unknown, unknown, { id: string }>(
  importDataUrls.id,
)

export type ImportDataEntrySeekSlice = SeekSlice<
  ImportDataDay,
  string,
  unknown,
  unknown,
  { id: string }
>

export type ImportDataEntryStore = ImportDataEntrySeekSlice & ImportDataDraftSlice

const createImportDataEntrySeekSlice = createSeekSlice<
  ImportDataDay,
  string,
  unknown,
  unknown,
  { id: string }
>(
  importDataUrls.entry,
  (day) => day.date,
  (a, b) => (a < b ? -1 : a > b ? 1 : 0),
)

/** Queue of the import page: seeking, `load`, batch sync and later barrier actions (D-09, D-29). */
export const importDataQueue = createExclusiveQueue()

const createImportDataEntryDraftSlice = createImportDataDraftSlice({
  queue: importDataQueue,
  reloadImport: () => useImportDataStore.getState().fetch(),
})

/**
 * Page store of the import entries: the seek slice is the server base (read only, used unchanged),
 * the draft slice holds the draft layers and sends them in batches. Seek calls that change the list
 * data go through `importDataQueue` at the call sites (D-29); the batch sync queues itself.
 */
const createImportDataEntryStore: StateCreator<ImportDataEntryStore> = (...args) => ({
  ...createImportDataEntrySeekSlice(...args),
  ...createImportDataEntryDraftSlice(...args),
})

export const useImportDataEntryStore = create<ImportDataEntryStore>(createImportDataEntryStore)

interface ImportDataLinkingStore {
  /** The entry being linked: the page is in linking mode while it is set. */
  entryId?: string
  start: (entryId: string) => void
  cancel: () => void
}

/** Linking mode of the import page (D-52): UI state only, the link itself is a staged snapshot. */
export const useImportDataLinkingStore = create<ImportDataLinkingStore>((set) => ({
  entryId: undefined,
  start: (entryId) => set({ entryId }),
  cancel: () => set({ entryId: undefined }),
}))
