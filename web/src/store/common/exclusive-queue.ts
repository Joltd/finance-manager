export interface ExclusiveQueue {
  /** Runs `task` after every task queued before it has settled (a failed task does not stop the queue). */
  run: <T>(task: () => Promise<T>) => Promise<T>
  /**
   * Like `run`, but while a task with the same `key` is queued and has not started yet, returns
   * that task's promise instead of queueing another one. Once the task has started, the next call
   * queues a new task. Use one kind of task (and result type) per key.
   */
  runOnce: <T>(key: string, task: () => Promise<T>) => Promise<T>
}

/**
 * A queue that runs async tasks one at a time, in the order they were queued.
 *
 * Rules for tasks:
 * - read state when the task starts (`get()` / `getState()` inside the task), not when queueing it;
 * - never await another task of the same queue from inside a task (deadlock);
 * - a task that carries data captured when it was queued must check that the data is still
 *   current (e.g. the store generation) before applying it.
 */
export function createExclusiveQueue(): ExclusiveQueue {
  let tail: Promise<unknown> = Promise.resolve()
  const waiting = new Map<string, Promise<unknown>>()

  const run = <T>(task: () => Promise<T>): Promise<T> => {
    const next = tail.then(task)
    tail = next.catch(() => undefined)
    return next
  }

  const runOnce = <T>(key: string, task: () => Promise<T>): Promise<T> => {
    const queued = waiting.get(key)
    if (queued) return queued as Promise<T>
    const next = run(() => {
      waiting.delete(key)
      return task()
    })
    waiting.set(key, next)
    return next
  }

  return { run, runOnce }
}
