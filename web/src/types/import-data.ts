import { Amount } from '@/types/common/amount'
import { AccountReference } from '@/types/account'
import { Operation, OperationType } from '@/types/operation'
import { DateRange } from '@/types/common/common'

export enum ImportDataParsingStatus {
  CREATED = 'CREATED',
  PARSING = 'PARSING',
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
  actual: Amount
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

export interface ImportDataEntryUpdate {
  date: string
  type: OperationType
  amountFrom?: Amount
  accountFrom?: AccountReference
  amountTo?: Amount
  accountTo?: AccountReference
  description?: string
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
