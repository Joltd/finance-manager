import { buildPath } from '@/lib/api'

export const importDataUrls = {
  root: '/api/v1/import-data',
  id: '/api/v1/import-data/:id',
  entry: '/api/v1/import-data/:id/entry',
  entryBatch: '/api/v1/import-data/:id/entry/batch',
  begin: '/api/v1/import-data/begin',
  commit: '/api/v1/import-data/:id/commit',
  actualBalance: '/api/v1/import-data/:id/actual-balance',
}

export const importDataChannels = {
  data: (id: string) => buildPath(importDataUrls.id, { id }),
}
