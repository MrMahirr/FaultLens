import { isCancel } from "axios";
import { QueryClient } from "@tanstack/react-query";
import { runInProject } from "@/shared/api/client";

/**
 * Makes every query and mutation function of `client` run only while `projectId` is the active
 * project. react-query calls these functions again on retries, and a mutation of an unmounted
 * component (an undo toast) can fire late: both would otherwise be sent with whichever project is
 * active by then. Wrapping happens where react-query resolves the options, so no call site changes.
 */
function bindToProject(client: QueryClient, projectId: number): void {
  const queryOptions = client.defaultQueryOptions.bind(client);
  const mutationOptions = client.defaultMutationOptions.bind(client);

  client.defaultQueryOptions = ((options) => {
    const resolved = queryOptions(options);
    const { queryFn } = resolved;
    return typeof queryFn === "function"
      ? {
          ...resolved,
          queryFn: (context: never) =>
            runInProject(projectId, () => Promise.resolve(queryFn(context))),
        }
      : resolved;
  }) as QueryClient["defaultQueryOptions"];

  client.defaultMutationOptions = ((options) => {
    const resolved = mutationOptions(options);
    const { mutationFn } = resolved;
    return mutationFn
      ? {
          ...resolved,
          mutationFn: (variables: never, context: never) =>
            runInProject(projectId, () => Promise.resolve(mutationFn(variables, context))),
        }
      : resolved;
  }) as QueryClient["defaultMutationOptions"];
}

/**
 * A cancelled request is not a failure: the user moved to another project (see runInProject), or
 * left the page. Every mutation's `onError` is where an error toast comes from, and showing one
 * for a cancellation would blame the project the user just opened for a write that belonged to
 * the one they left. Doing it here keeps every hook free of the check.
 */
function ignoreCancellations(client: QueryClient): void {
  const mutationOptions = client.defaultMutationOptions.bind(client);

  client.defaultMutationOptions = ((options) => {
    const resolved = mutationOptions(options);
    const { onError } = resolved;
    return onError
      ? {
          ...resolved,
          onError: (error: unknown, ...rest: never[]) =>
            isCancel(error)
              ? undefined
              : (onError as (...args: unknown[]) => unknown)(error, ...rest),
        }
      : resolved;
  }) as QueryClient["defaultMutationOptions"];
}

/**
 * Factory for TanStack Query clients.
 * Each project mounts its own client (keyed by projectId) so switching projects
 * rebuilds the cache from scratch and never exposes data from another project.
 * Pass `projectId` for that project-scoped client: its requests are bound to the project.
 * - staleTime: 30s
 * - gcTime: 5m
 * - queries.retry: 2
 * - mutations.retry: 0 (mutations are non-idempotent and must never resend rejected 4xx or timed-out writes)
 * - refetchOnWindowFocus: false
 * - a cancelled mutation never reaches its `onError` (no error toast for it)
 */
export function createQueryClient(projectId?: number | null): QueryClient {
  const client = new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 1000 * 30,
        gcTime: 1000 * 60 * 5,
        retry: 2,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: 0,
      },
    },
  });
  ignoreCancellations(client);
  if (projectId != null) {
    bindToProject(client, projectId);
  }
  return client;
}

export const queryClient = createQueryClient();
