import { CheckIcon } from 'lucide-react'
import { Flow } from '@/components/common/layout/flow'
import { Group } from '@/components/common/layout/group'
import { Stack } from '@/components/common/layout/stack'
import { Typography } from '@/components/common/typography/typography'
import { Button } from '@/components/ui/button'
import { add } from '@/types/common/amount'
import { ImportDataTotal } from '@/types/import-data'
import { useImportDataActions } from './import-data-actions'
import { ImportDataAmountList } from './import-data-amounts'

/**
 * Expected balance after import (`balance + parsed` per currency) and Commit. Actual balance and
 * Difference need backend data (stage 11, D-43).
 */
export function ImportDataFooter({ id, totals }: { id: string; totals: ImportDataTotal[] }) {
  const { loading, commit } = useImportDataActions()

  return (
    <footer className="shrink-0">
      <Group title="Balance after import">
        <Flow align="end" gap={4} className="justify-between">
          <Stack gap={2} className="min-w-0">
            <Typography as="span" variant="muted" className="text-xs">
              Expected
            </Typography>
            <ImportDataAmountList
              amounts={totals.map((total) => add(total.balance, total.parsed))}
            />
          </Stack>
          <Button size="sm" className="ml-auto" disabled={loading} onClick={() => void commit(id)}>
            <CheckIcon className="size-3.5" />
            Commit
          </Button>
        </Flow>
      </Group>
    </footer>
  )
}
