'use client'

import { SparklesIcon, WandSparklesIcon } from 'lucide-react'

import { Stack } from '@/components/common/layout/stack'
import { Typography } from '@/components/common/typography/typography'
import { Badge } from '@/components/ui/badge'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { cn } from '@/lib/utils'
import { AccountReference, AccountType } from '@/types/account'
import { ImportDataEntryData, ImportDataSuggestion, SuggestionSource } from '@/types/import-data'

export const SUGGESTION_SOURCE_LABELS: Record<SuggestionSource, string> = {
  [SuggestionSource.EXACT_KEY]: 'Merchant history',
  [SuggestionSource.MCC]: 'MCC history',
  [SuggestionSource.BANK_CATEGORY]: 'Bank category history',
  [SuggestionSource.SAME_IMPORT]: 'This import',
}

export function autoAssignText(entry: ImportDataEntryData): string | undefined {
  if (!entry.autoAssignSource) return undefined
  const source = SUGGESTION_SOURCE_LABELS[entry.autoAssignSource] ?? entry.autoAssignSource
  return entry.autoAssignReason ? `${source}: ${entry.autoAssignReason}` : source
}

export function AutoAssignMark({
  entry,
  className,
}: {
  entry: ImportDataEntryData
  className?: string
}) {
  const text = autoAssignText(entry)
  if (!text) return null
  return (
    <Tooltip>
      <TooltipTrigger asChild>
        <Badge
          variant="secondary"
          tabIndex={0}
          aria-label={`Category assigned automatically. ${text}`}
          className={cn('size-5 shrink-0 bg-primary/10 p-0 text-primary', className)}
        >
          <WandSparklesIcon />
        </Badge>
      </TooltipTrigger>
      <TooltipContent className="max-w-[min(24rem,calc(100vw-2rem))]">
        <div className="font-medium">Category assigned automatically</div>
        <div>{text}</div>
      </TooltipContent>
    </Tooltip>
  )
}

export function selectSuggestions(
  suggestions: ImportDataSuggestion[],
  accountType: AccountType,
): ImportDataSuggestion[] {
  return suggestions.filter(
    (suggestion) => suggestion.account.type === accountType && !suggestion.account.deleted,
  )
}

export function ImportDataEntryCategoryHints({
  entry,
  autoAssigned,
  accountType,
  counterpart,
  onSelect,
}: {
  entry: ImportDataEntryData
  autoAssigned: boolean
  accountType: AccountType
  counterpart?: AccountReference
  onSelect: (account: AccountReference) => void
}) {
  const suggestions = selectSuggestions(entry.suggestions, accountType)
  if (!autoAssigned && suggestions.length === 0) return null

  return (
    <Stack gap={3}>
      {autoAssigned && (
        <Stack
          orientation="horizontal"
          align="start"
          gap={2}
          className="rounded-md border bg-primary/5 px-3 py-2"
        >
          <WandSparklesIcon className="mt-0.5 size-4 shrink-0 text-primary" />
          <Stack gap={1} className="min-w-0">
            <Typography variant="small">Category assigned automatically</Typography>
            <Typography variant="muted" className="text-xs">
              {autoAssignText(entry)}
            </Typography>
          </Stack>
        </Stack>
      )}
      {suggestions.length > 0 && (
        <Stack gap={1}>
          <Typography variant="small" className="flex items-center gap-1 text-muted-foreground">
            <SparklesIcon className="size-3" />
            Suggested
          </Typography>
          {suggestions.map((suggestion) => {
            const selected = suggestion.account.id === counterpart?.id
            return (
              <button
                key={suggestion.account.id}
                type="button"
                aria-pressed={selected}
                onClick={() => onSelect(suggestion.account)}
                className={cn(
                  'flex min-w-0 items-center gap-3 rounded-md px-2 py-1.5 text-left transition-colors hover:bg-muted focus-visible:ring-[3px] focus-visible:ring-ring/50 focus-visible:outline-none',
                  selected && 'bg-muted',
                )}
              >
                <span className="min-w-0 flex-1">
                  <span className="block truncate text-sm">{suggestion.account.name}</span>
                  {suggestion.description && (
                    <span className="block text-xs break-words text-muted-foreground">
                      {suggestion.description}
                    </span>
                  )}
                </span>
                <SuggestionShare suggestion={suggestion} />
              </button>
            )
          })}
        </Stack>
      )}
    </Stack>
  )
}

export function SuggestionShare({ suggestion }: { suggestion: ImportDataSuggestion }) {
  const share = Math.min(Math.max(suggestion.score, 0), 1)
  return (
    <span className="flex shrink-0 items-center gap-1.5" title={suggestion.description}>
      <span className="h-1 w-10 overflow-hidden rounded-full bg-muted">
        <span className="block h-full bg-primary/60" style={{ width: `${share * 100}%` }} />
      </span>
      <span className="w-8 text-right text-xs text-muted-foreground">
        {Math.round(share * 100)}%
      </span>
    </span>
  )
}
