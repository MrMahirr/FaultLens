import type { ReactNode } from "react";
import { cn } from "@/shared/lib/utils";
import { INCIDENT_SERVICE } from "./storyData";

interface SceneFrameProps {
  time: string;
  children: ReactNode;
  bodyClassName?: string;
}

/**
 * Shared frame for all five incident scenes so they read as one screen evolving over time.
 */
export function SceneFrame({ time, children, bodyClassName }: SceneFrameProps) {
  return (
    <div className="flex h-full min-h-[300px] w-full min-w-0 flex-col overflow-hidden rounded-[16px] border border-[var(--line-2)] bg-[var(--surface)]">
      <div className="flex shrink-0 items-center justify-between gap-3 border-b border-[var(--line)] px-4 py-2.5">
        <span className="truncate font-mono text-[12.5px] font-medium text-[var(--fg-2)]">
          {INCIDENT_SERVICE}
        </span>
        <span className="shrink-0 font-mono text-[12px] tabular-nums text-[var(--fg-3)]">
          {time}
        </span>
      </div>
      <div
        className={cn(
          "relative flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden",
          bodyClassName,
        )}
      >
        {children}
      </div>
    </div>
  );
}
