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
  actual?: Amount
  balance: Amount
}

export interface ImportData {
  id: string
  account: AccountReference
  currency?: string
  dateRange?: DateRange
  parsingStatus: ImportDataParsingStatus
  message?: string
  totals: ImportDataTotal[]
  matchedCount: number
  newCount: number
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
  hidden: boolean
  raw: string
  suggestions: ImportDataSuggestion[]
  autoAssignSource?: SuggestionSource
  autoAssignReason?: string
}

export enum SuggestionSource {
  EXACT_KEY = 'EXACT_KEY',
  MCC = 'MCC',
  BANK_CATEGORY = 'BANK_CATEGORY',
  SAME_IMPORT = 'SAME_IMPORT',
}

export interface ImportDataSuggestion {
  account: AccountReference
  score: number
  description?: string
}

export interface ImportDataEntryBatchResult {
  errors: Record<string, string>
}

export interface ImportDataDay {
  date: string
  totals: ImportDataTotal[]
  entries: ImportDataEntryData[]
  operations: Operation[]
}
