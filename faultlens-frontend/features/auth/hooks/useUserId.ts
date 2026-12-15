"use client";

import { useMemo } from "react";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { decodeJwt } from "@/shared/lib/jwt";

/** Id of the signed-in user (the access token's subject); null while no token is held. */
export function useUserId(): string | null {
  const token = useAuthStore((state) => state.token);
  return useMemo(() => (token ? (decodeJwt(token)?.sub ?? null) : null), [token]);
}
