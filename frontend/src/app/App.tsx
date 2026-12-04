import * as React from "react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { BrowserRouter } from "react-router-dom";
import { createAppQueryClient } from "@/app/queryClient";
import { AppRoutes } from "@/app/router";
import { AuthProvider } from "@/auth/AuthProvider";

/**
 * Router-agnostic application providers wrapper used by both production root and tests.
 */
export function AppProviders({
  children,
  client,
}: {
  children: React.ReactNode;
  client?: QueryClient;
}) {
  const [queryClient] = React.useState(() => client ?? createAppQueryClient());

  return (
    <QueryClientProvider client={queryClient}>
      <AuthProvider>{children}</AuthProvider>
    </QueryClientProvider>
  );
}

/**
 * Production application root with BrowserRouter and full Phase 1 route tree.
 */
export function App() {
  return (
    <AppProviders>
      <BrowserRouter>
        <AppRoutes />
      </BrowserRouter>
    </AppProviders>
  );
}
