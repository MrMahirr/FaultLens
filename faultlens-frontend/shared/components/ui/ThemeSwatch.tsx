import { cn } from "@/shared/lib/utils";
import type { ThemeId } from "@/shared/lib/theme";

interface ThemeSwatchProps {
  theme: ThemeId;
  size?: "sm" | "lg";
  className?: string;
}

/**
 * Decorative preview of a theme's own palette (bg, surface, primary, signal) using
 * `data-theme` so it always renders that theme's tokens regardless of the active theme.
 */
export function ThemeSwatch({ theme, size = "sm", className }: ThemeSwatchProps) {
  if (size === "lg") {
    return (
      <span
        data-theme={theme}
        aria-hidden="true"
        className={cn(
          "flex h-14 w-full items-center overflow-hidden rounded-[var(--r-sm)] border border-[var(--line-2)] p-2",
          className,
        )}
        style={{ background: "var(--bg)" }}
      >
        <span
          className="flex h-full w-full items-center justify-between gap-2 rounded-[var(--r-xs)] border px-2.5"
          style={{ background: "var(--surface)", borderColor: "var(--line)" }}
        >
          <span className="h-2.5 w-10 rounded-full" style={{ background: "var(--primary-bg)" }} />
          <span
            className="h-2.5 w-2.5 shrink-0 rounded-full"
            style={{ background: "var(--signal)" }}
          />
        </span>
      </span>
    );
  }

  return (
    <span
      data-theme={theme}
      aria-hidden="true"
      className={cn(
        "inline-flex h-[18px] w-[34px] shrink-0 overflow-hidden rounded-[var(--r-xs)] border border-[var(--line-2)]",
        className,
      )}
    >
      <span className="flex-1" style={{ background: "var(--bg)" }} />
      <span className="flex-1" style={{ background: "var(--surface)" }} />
      <span className="flex-1" style={{ background: "var(--primary-bg)" }} />
      <span className="flex-1" style={{ background: "var(--signal)" }} />
    </span>
  );
}
