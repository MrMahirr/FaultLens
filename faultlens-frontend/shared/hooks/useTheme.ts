"use client";

import { useUIStore } from "@/shared/store/ui.store";

/**
 * Current theme id and setter. The DOM attribute itself is written by ThemeProvider.
 */
export function useTheme() {
  const theme = useUIStore((state) => state.theme);
  const setTheme = useUIStore((state) => state.setTheme);

  return { theme, setTheme };
}
