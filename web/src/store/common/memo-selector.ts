/**
 * Creates a selector that recomputes its result only when its inputs change.
 *
 * `inputs` picks the values the result depends on, `compute` derives the result from them.
 * While every input is the same reference as on the previous call, the cached result is
 * returned as is, so the selector is safe to pass to a zustand hook (stable snapshot)
 * and cheap to call from store actions via `selector(get())`.
 *
 * ```ts
 * const selectView = createMemoSelector(
 *   (s: Store) => [s.data, s.pending] as const,
 *   (data, pending) => buildView(data, pending),
 * )
 * const view = useStore(selectView)
 * ```
 *
 * Constraints:
 * - The cache holds a single result. A selector shared between several store instances or
 *   called with different parameters keeps invalidating itself: create one selector per
 *   instance / parameter instead.
 * - Inputs are compared by reference. `inputs` must return store fields as they are,
 *   not newly built values (e.g. no `s.items.filter(...)`), otherwise every call recomputes.
 * - `compute` must be pure: no store access, no side effects.
 *
 * TODO: if memoized selectors become common (especially parametrized ones), replace this
 * implementation with `createSelector` from `reselect` (v5 uses `weakMapMemoize` with
 * multiple cache entries by default); the call shape stays almost the same.
 */
export function createMemoSelector<TState, TInputs extends readonly unknown[], TResult>(
  inputs: (state: TState) => TInputs,
  // Input types come from `inputs` only (NoInfer); `-readonly` lets `[...] as const` feed the
  // parameter list of `compute`.
  compute: (...inputs: NoInfer<{ -readonly [K in keyof TInputs]: TInputs[K] }>) => TResult,
): (state: TState) => TResult {
  let lastInputs: TInputs | undefined
  let lastResult: TResult

  return (state: TState): TResult => {
    const nextInputs = inputs(state)
    if (
      lastInputs !== undefined &&
      lastInputs.length === nextInputs.length &&
      nextInputs.every((value, index) => Object.is(value, lastInputs![index]))
    ) {
      return lastResult
    }
    lastInputs = nextInputs
    lastResult = compute(...nextInputs)
    return lastResult
  }
}
