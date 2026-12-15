"use client";

import { useAuthStore } from "@/features/auth/store/auth.store";
import { roleOf } from "./useCan";

/**
 * Whether the account is a platform administrator (the global ADMIN role of the token; the
 * backend derives ROLE_PLATFORM_ADMIN from it). It ignores the role in any project: platform
 * screens are about the whole installation. The UI only hides links, the API enforces it.
 */
export function usePlatformAdmin(): boolean {
  const token = useAuthStore((state) => state.token);
  const storedRole = useAuthStore((state) => state.user?.role);
  return roleOf(token, storedRole) === "ADMIN";
}
