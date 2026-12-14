import { Amount } from '@/types/common/amount'
import { AccountReference } from '@/types/account'
import { Operation, OperationType } from '@/types/operation'
import { DateRange } from '@/types/common/common'

export enum ImportDataParsingStatus {
  CREATED = 'CREATED',
  PARSING = 'PARSING',
  PREPARATION = 'PREPARATION',
  INTERPRETATION = 'INTERPRETATION',
  LINKING = 'LINKING',
  CALCULATION = 'CALCULATION',
  DONE = 'DONE',
  FAILED = 'FAILED',
}

export interface ImportDataTotal {
  currency: string
  parsed: Amount
  /** @deprecated not calculated, totals are based on parsed only */
  suggested: Amount
  /** @deprecated not calculated, totals are based on parsed only */
  operation: Amount
  /** Entered by the user, only in the totals of the import; absent until entered (D-69). */
  actual?: Amount
  balance: Amount
  valid: boolean
}

export interface ImportData {
  id: string
  account: AccountReference
  currency?: string
  dateRange?: DateRange
  parsingStatus: ImportDataParsingStatus
  message?: string
  valid: boolean
  totals: ImportDataTotal[]
  /** Entries of the whole import with a date (D-65): linked to an operation. */
  matchedCount: number
  /** Neither hidden nor linked. */
  newCount: number
  /** New entries that are not valid yet (mostly without a counterpart); Commit waits for them (D-67). */
  needCategoryCount: number
}

export interface ImportDataEntryData {
  id: string
  date?: string
  type?: OperationType
  amountFrom?: Amount
  accountFrom?: AccountReference
  amountTo?: Amount
  accountTo?: AccountReference
  description?: string
  operationId?: string
  /** Left out of totals and commit (D-22); only an entry without `operationId` is hidden (D-15). */
  hidden: boolean
  raw: string
  suggestions: ImportDataSuggestion[]
}

export interface ImportDataSuggestion {
  account: AccountReference
  score: number
}

/** Response of the batch endpoint: error text by entry id for each rejected snapshot (D-02, D-32). */
export interface ImportDataEntryBatchResult {
  errors: Record<string, string>
}

/**
 * Normalized day (D-12): `entries` reference operations by `operationId`; `operations` holds the operations
 * linked to entries of this day (any date) first, then free operations of this date.
 */
export interface ImportDataDay {
  date: string
  valid: boolean
  totals: ImportDataTotal[]
  entries: ImportDataEntryData[]
  operations: Operation[]
}
