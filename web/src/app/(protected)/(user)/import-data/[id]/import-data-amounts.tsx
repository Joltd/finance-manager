import React from 'react'
import { Flow } from '@/components/common/layout/flow'
import { Stack } from '@/components/common/layout/stack'
import { AmountLabel } from '@/components/common/typography/amount-label'
import { Typography } from '@/components/common/typography/typography'
import { cn } from '@/lib/utils'
import { Amount } from '@/types/common/amount'

/** A muted label followed by one amount per currency in a line, e.g. the day total. */
export function ImportDataAmounts({
  label,
  amounts,
  className,
}: {
  label: React.ReactNode
  amounts: Amount[]
  className?: string
}) {
  if (!amounts.length) return null

  return (
    <Flow align="center" gap={2} className={cn('justify-end', className)}>
      <Typography as="span" variant="muted" className="text-xs">
        {label}
      </Typography>
      {amounts.map((amount) => (
        <AmountLabel key={amount.currency} amount={amount} />
      ))}
    </Flow>
  )
}

/** Amounts one under another, one per currency, e.g. balances in the header and footer. */
export function ImportDataAmountList({ amounts }: { amounts: Amount[] }) {
  return (
    <Stack align="start" gap={2}>
      {amounts.map((amount) => (
        <AmountLabel key={amount.currency} amount={amount} />
      ))}
    </Stack>
  )
}
