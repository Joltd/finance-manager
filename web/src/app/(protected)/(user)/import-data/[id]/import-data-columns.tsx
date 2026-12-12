'use client'

import type { CSSProperties, ReactNode } from 'react'
import type { Layout as PanelLayout } from 'react-resizable-panels'
import { ResizableHandle, ResizablePanel, ResizablePanelGroup } from '@/components/ui/resizable'

export const DATABASE_PANEL = 'database'
export const FILE_PANEL = 'file'

export const defaultColumnsLayout: PanelLayout = { [DATABASE_PANEL]: 40, [FILE_PANEL]: 60 }

/**
 * Container of the import list. In Side by side mode one resize layer is drawn over the whole
 * scroll area, so date groups and rows stay in one document flow. Rows read the width of the
 * database column from `--import-left`: it is set in `cqw` of this container, the same box the
 * panel group measures, so the row gutter stays under the resize handle.
 */
export function ImportDataColumns({
  children,
  split,
  layout,
  onLayoutChange,
}: {
  children: ReactNode
  split: boolean
  layout: PanelLayout
  onLayoutChange: (layout: PanelLayout) => void
}) {
  const style = {
    '--import-left': `${layout[DATABASE_PANEL] ?? defaultColumnsLayout[DATABASE_PANEL]}cqw`,
  } as CSSProperties

  return (
    <div className="@container relative isolate flex min-h-0 flex-1 flex-col" style={style}>
      {split && (
        <div className="pointer-events-none absolute inset-0 z-10 hidden md:block">
          <ResizablePanelGroup
            orientation="horizontal"
            defaultLayout={layout}
            onLayoutChange={onLayoutChange}
          >
            <ResizablePanel id={DATABASE_PANEL} minSize={180} aria-label="Database column" />
            <ResizableHandle
              aria-label="Resize import columns"
              className="pointer-events-auto after:w-3 hover:bg-primary focus-visible:bg-primary"
            />
            <ResizablePanel id={FILE_PANEL} minSize={380} aria-label="Import column" />
          </ResizablePanelGroup>
        </div>
      )}
      {children}
    </div>
  )
}
