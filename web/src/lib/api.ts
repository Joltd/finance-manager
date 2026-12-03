import { NextRequest, NextResponse } from 'next/server'
import { Method } from 'axios'
import api from '@/lib/axios'
import type { BackendRequestOptions, BackendResponse } from '@/types/common/common'

const BACKEND_HOST = process.env.BACKEND_HOST

export function buildPath(template: string, params: Record<string, string> | undefined): string {
  if (!params) return template
  return Object.entries(params).reduce(
    (acc, [key, value]) => acc.replace(`:${key}`, encodeURIComponent(value)),
    template,
  )
}

export interface ApiRequest<
  TBody = unknown,
  TQuery = unknown,
  TPath extends Record<string, string> = Record<string, string>,
> {
  path: string
  method?: Method
  pathParams?: TPath
  queryParams?: TQuery
  body?: TBody
  multipart?: boolean
  signal?: AbortSignal
}

/**
 * Client-side request to the backend API. Unwraps the `{ body, success, error }` envelope:
 * resolves with `body`, rejects with `Error(error)` when `success` is false.
 * Transport errors are rethrown as is (AxiosError), so callers can inspect the status.
 */
export async function apiRequest<
  TData = unknown,
  TBody = unknown,
  TQuery = unknown,
  TPath extends Record<string, string> = Record<string, string>,
>(request: ApiRequest<TBody, TQuery, TPath>): Promise<TData> {
  const { path, method = 'GET', pathParams, queryParams, body, multipart = false, signal } = request
  const response = await api.request<BackendResponse<TData>>({
    url: buildPath(path, pathParams),
    method,
    data: body,
    params: queryParams,
    headers: multipart ? { 'Content-Type': 'multipart/form-data' } : undefined,
    signal,
  })
  if (!response.data.success) {
    throw new Error(response.data.error)
  }
  return response.data.body
}

export async function backendRequest(
  path: string,
  search: string = '',
  options?: RequestInit,
): Promise<Response> {
  const actualUrl = `${BACKEND_HOST}${path}${search}`
  return fetch(actualUrl, {
    ...options,
    // @ts-expect-error — Node 18+ fetch option
    duplex: 'half',
  })
}

export async function backendNextRequest(
  req: NextRequest,
  options?: BackendRequestOptions,
): Promise<NextResponse> {
  const { pathname, search } = req.nextUrl

  const headers = new Headers({
    ...Object.fromEntries(req.headers.entries()),
    ...(options?.headers ?? {}),
  })
  headers.delete('host')

  const body =
    req.method !== 'GET' && req.method !== 'HEAD'
      ? (options?.body ?? (await req.arrayBuffer()))
      : undefined

  const response = await backendRequest(pathname, search, {
    method: req.method,
    headers,
    body,
  })

  return new NextResponse(response.body, {
    status: response.status,
    headers: response.headers,
  })
}
