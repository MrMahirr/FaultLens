"use client";

import { useId, useRef, type KeyboardEvent } from "react";
import { useTranslations } from "next-intl";
import { Building2, Check, User } from "lucide-react";
import type { WorkspaceType } from "@/features/workspaces/types/workspace.types";
import { cn } from "@/shared/lib/utils";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";

interface AccountTypePickerProps {
  value: WorkspaceType;
  onChange: (value: WorkspaceType) => void;
  disabled?: boolean;
}

const OPTIONS: { type: WorkspaceType; icon: typeof User; key: "personal" | "company" }[] = [
  { type: "PERSONAL", icon: User, key: "personal" },
  { type: "COMPANY", icon: Building2, key: "company" },
];

/**
 * Instrument hairline radio-card selector for PERSONAL vs COMPANY account registration (P11 / A7).
 *
 * WAI-ARIA radio group: roving tabindex, arrow keys move selection AND focus, Home/End jump to
 * the first/last option. The selected card carries a check mark so the state never relies on
 * colour alone; focus uses the global `:focus-visible` ring like every other control.
 */
export function AccountTypePicker({ value, onChange, disabled }: AccountTypePickerProps) {
  const t = useTranslations("auth.register.accountType");
  const baseId = useId();
  const labelId = `${baseId}-label`;
  const motionAllowed = useMotionAllowed();
  const optionRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const select = (index: number) => {
    onChange(OPTIONS[index].type);
    optionRefs.current[index]?.focus();
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    if (disabled) return;
    const last = OPTIONS.length - 1;
    switch (event.key) {
      case "ArrowRight":
      case "ArrowDown":
        event.preventDefault();
        select(index === last ? 0 : index + 1);
        break;
      case "ArrowLeft":
      case "ArrowUp":
        event.preventDefault();
        select(index === 0 ? last : index - 1);
        break;
      case "Home":
        event.preventDefault();
        select(0);
        break;
      case "End":
        event.preventDefault();
        select(last);
        break;
    }
  };

  return (
    <div className="field">
      <span id={labelId} className="label">
        {t("label")}
      </span>
      <div
        role="radiogroup"
        aria-labelledby={labelId}
        className="grid grid-cols-1 sm:grid-cols-2 gap-2.5"
      >
        {OPTIONS.map(({ type, icon: Icon, key }, index) => {
          const selected = value === type;
          const titleId = `${baseId}-${key}-title`;
          const descId = `${baseId}-${key}-desc`;
          return (
            <button
              key={type}
              ref={(node) => {
                optionRefs.current[index] = node;
              }}
              type="button"
              role="radio"
              aria-checked={selected}
              aria-labelledby={titleId}
              aria-describedby={descId}
              tabIndex={selected ? 0 : -1}
              disabled={disabled}
              onClick={() => onChange(type)}
              onKeyDown={(e) => handleKeyDown(e, index)}
              className={cn(
                "relative text-left p-3 rounded-[var(--r-sm)] border bg-[var(--surface)] cursor-pointer",
                "flex flex-col gap-1.5",
                motionAllowed && "transition-colors duration-150",
                selected
                  ? "border-[var(--fg)] bg-[var(--raised)]"
                  : "border-[var(--line-2)] hover:border-[var(--line-3)]",
                disabled && "opacity-50 cursor-not-allowed",
              )}
            >
              <span className="row gap-2 pr-6">
                <Icon
                  size={15}
                  className={selected ? "text-accent" : "text-text-muted"}
                  aria-hidden="true"
                />
                <span id={titleId} className="h3 text-[13.5px]">
                  {t(`${key}Title`)}
                </span>
              </span>
              <span id={descId} className="xs t3 leading-snug">
                {t(`${key}Desc`)}
              </span>
              {selected && (
                <span
                  className="absolute right-2.5 top-2.5 inline-flex h-4 w-4 items-center justify-center rounded-full bg-[var(--fg)] text-[var(--bg)]"
                  aria-hidden="true"
                >
                  <Check size={11} strokeWidth={3} />
                </span>
              )}
            </button>
          );
        })}
      </div>
    </div>
  );
}
