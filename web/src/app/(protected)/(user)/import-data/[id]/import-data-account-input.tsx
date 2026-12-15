'use client'

import { SparklesIcon } from 'lucide-react'

import { accountUrls } from '@/api/account'
import { ComboboxGroup, ComboboxInput } from '@/components/common/input/combobox-input'
import { useRequest } from '@/hooks/use-request'
import { cn } from '@/lib/utils'
import { useImportDataEntryStore, useImportDataStore } from '@/store/import-data/import-data'
import { useOperationPresetStore } from '@/store/operation-preset'
import { Account, AccountReference, AccountType } from '@/types/account'
import { ImportDataEntryData, ImportDataParsingStatus } from '@/types/import-data'
import { OperationType } from '@/types/operation'
import { selectSuggestions, SuggestionShare } from './import-data-auto-assign'

type CounterpartSide = 'accountFrom' | 'accountTo'

const SUGGESTED_GROUP = 'suggested'

const counterpartTypes: Record<OperationType, AccountType> = {
  [OperationType.EXPENSE]: AccountType.EXPENSE,
  [OperationType.INCOME]: AccountType.INCOME,
  [OperationType.TRANSFER]: AccountType.ACCOUNT,
  [OperationType.EXCHANGE]: AccountType.ACCOUNT,
}

export function resolveCounterpartSide(
  entry: ImportDataEntryData,
  mainAccountId: string,
): CounterpartSide | undefined {
  switch (entry.type) {
    case OperationType.EXPENSE:
      return 'accountTo'
    case OperationType.INCOME:
      return 'accountFrom'
    case OperationType.TRANSFER:
    case OperationType.EXCHANGE:
      if (entry.accountFrom?.id === mainAccountId) return 'accountTo'
      if (entry.accountTo?.id === mainAccountId) return 'accountFrom'
      return undefined
    default:
      return undefined
  }
}

export function ImportDataAccountInput({
  entry,
  mainAccount,
  side,
  className,
}: {
  entry: ImportDataEntryData
  mainAccount: AccountReference
  side: CounterpartSide
  className?: string
}) {
  const { data: importData } = useImportDataStore()
  const presetStore = useOperationPresetStore()
  const accountType = counterpartTypes[entry.type!]

  const searchReq = useRequest<AccountReference[], unknown, { type?: AccountType; mask?: string }>(
    accountUrls.reference,
    { method: 'GET' },
  )
  const createReq = useRequest<Account, Account>(accountUrls.root)
  const stage = useImportDataEntryStore((s) => s.stage)
  // `entry` is the visible state: a staged choice shows up right away through the draft layers
  const value = entry[side]

  const validSuggestions = selectSuggestions(entry.suggestions, accountType)
  const suggestions = validSuggestions.map((suggestion) => suggestion.account)
  const suggestionById = new Map(
    validSuggestions.map((suggestion) => [suggestion.account.id, suggestion]),
  )

  const search = (mask: string) =>
    searchReq.submit({ queryParams: { type: accountType, mask: mask || undefined } })

  const create = async (name: string): Promise<AccountReference> => {
    const account = await createReq.submit({
      body: { name, type: accountType, deleted: false },
    })
    return {
      id: account.id!,
      name: account.name,
      type: account.type,
      deleted: account.deleted,
      reviseDate: account.reviseDate,
    }
  }

  const handleChange = (account: AccountReference) => {
    if (!entry.date || !entry.type) return
    const mainSide: CounterpartSide = side === 'accountTo' ? 'accountFrom' : 'accountTo'
    stage([{ ...entry, [mainSide]: mainAccount, [side]: account }])
    presetStore.registerAccountUsage(account)
  }

  const groups: ComboboxGroup<AccountReference>[] = [
    {
      key: SUGGESTED_GROUP,
      label: (
        <span className="flex items-center gap-1">
          <SparklesIcon className="size-3" />
          Suggested
        </span>
      ),
      items: suggestions,
      renderMeta: (account) => {
        const suggestion = suggestionById.get(account.id)
        return suggestion && <SuggestionShare suggestion={suggestion} />
      },
    },
    { key: 'accounts', label: 'Accounts', search },
  ]

  return (
    <ComboboxInput<AccountReference>
      size="sm"
      className={cn('w-auto max-w-64', className)}
      value={value}
      onChange={handleChange}
      getId={(account) => account.id}
      getLabel={(account) => account.name}
      groups={groups}
      onCreate={create}
      disabled={importData?.parsingStatus !== ImportDataParsingStatus.DONE}
      createLabel={(query) => `Create "${query}"`}
      placeholder={
        <>
          Choose account
          {suggestions.length > 0 && (
            <span className="rounded-sm bg-primary/10 px-1 text-primary">
              {suggestions.length} suggested
            </span>
          )}
        </>
      }
      renderValue={(account, { group }) => (
        <>
          {group === SUGGESTED_GROUP && <SparklesIcon className="size-3 shrink-0 text-primary" />}
          <span className="truncate">{account.name}</span>
        </>
      )}
    />
  )
}
