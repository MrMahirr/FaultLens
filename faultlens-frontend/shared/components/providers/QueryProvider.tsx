"use client";

import { QueryClientProvider } from "@tanstack/react-query";
import { createQueryClient } from "@/shared/lib/queryClient";
import { useEffect, useState, type ReactNode } from "react";

interface QueryProviderProps {
  /**
   * When set, scopes a fresh QueryClient to this project id.
   * Changing projectId remounts the provider, clears the previous cache and creates a
   * brand new QueryClient so data from the prior project is never shown.
   */
  projectId?: number | null;
  children: ReactNode;
}

function ScopedQueryProvider({
  projectId,
  children,
}: {
  projectId?: number | null;
  children: ReactNode;
}) {
  const [client] = useState(() => createQueryClient(projectId));

  useEffect(() => {
    return () => {
      client.clear();
    };
  }, [client]);

  return <QueryClientProvider client={client}>{children}</QueryClientProvider>;
}

export function QueryProvider({ projectId, children }: QueryProviderProps) {
  return (
    <ScopedQueryProvider key={projectId ?? "root"} projectId={projectId}>
      {children}
    </ScopedQueryProvider>
  );
}
