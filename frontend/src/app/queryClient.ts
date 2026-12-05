import { QueryClient } from "@tanstack/react-query";
import { ApiProblemError } from "@/api/client/problem";

/**
 * Creates a TanStack Query client tuned to skip retries on deterministic 4xx client errors.
 */
export function createAppQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        refetchOnWindowFocus: false,
        retry: (failureCount, error) => {
          if (error instanceof ApiProblemError && error.status >= 400 && error.status < 500) {
            return false;
          }
          return failureCount < 1;
        },
      },
      mutations: {
        retry: false,
      },
    },
  });
}
