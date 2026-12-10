import { StateCreator } from 'zustand'
import type { ImportDataEntryStore } from '@/store/import-data'

/** Draft layers of import entries. Empty for now: drafts arrive in stage 4. */
// eslint-disable-next-line @typescript-eslint/no-empty-object-type
export interface ImportDataDraftSlice {}

export const createImportDataDraftSlice: StateCreator<
  ImportDataEntryStore,
  [],
  [],
  ImportDataDraftSlice
> = () => ({})
