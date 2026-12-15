"use client";

import {
  useCallback,
  useEffect,
  useId,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent as ReactKeyboardEvent,
  type ReactNode,
} from "react";
import { Check, Search } from "lucide-react";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { cn } from "@/shared/lib/utils";
import { matchesQuery } from "../lib/search";

/* ── Types ─────────────────────────────────────────────────── */

export interface SwitcherOption {
  /** Unique within the list. */
  value: string;
  label: string;
  /** Second line, e.g. the slug. */
  description?: string;
  icon?: ReactNode;
  /** Small trailing text, e.g. the role. */
  hint?: string;
  /** Header the option sits under; consecutive options with the same group share it. */
  group?: string;
  /** Extra words the search also matches. */
  keywords?: string;
  /** A shortcut ("recently used") that makes no sense among search results. */
  onlyWithoutQuery?: boolean;
}

interface SwitcherPopoverProps {
  /** Names the search box and the list for screen readers. */
  label: string;
  /**
   * Read before the visible content of the trigger ("Project:"). The trigger carries no aria-label
   * of its own: its name is this prefix plus what is on it, so it always contains the visible name.
   */
  triggerPrefix: string;
  /** Full text for the tooltip when the visible name is truncated. */
  triggerTitle?: string;
  triggerClassName?: string;
  triggerContent: ReactNode;
  options: SwitcherOption[];
  /** Option shown with a check; the list opens on it. */
  selectedValue?: string;
  onSelect: (value: string) => void;
  searchPlaceholder: string;
  emptyLabel: string;
  /** Spoken after every search: "3 results". */
  resultsLabel: (count: number) => string;
  /** Actions below the list ("New project"); clicking a button or link in it closes the popover. */
  footer?: ReactNode;
  align?: "left" | "right";
  className?: string;
}

/* ── Component ─────────────────────────────────────────────── */

/**
 * A searchable list in a popover (the combobox pattern with a listbox): the trigger opens it on
 * Enter, Space, ↓ or any typed character (which starts the search); in it ↑ ↓ move, Enter picks,
 * Esc (also from the footer) closes and returns focus to the trigger, Home/End jump to the first and
 * last option. Focus stays in the search box, the highlighted
 * option is announced through aria-activedescendant.
 */
export function SwitcherPopover({
  label,
  triggerPrefix,
  triggerTitle,
  triggerClassName,
  triggerContent,
  options,
  selectedValue,
  onSelect,
  searchPlaceholder,
  emptyLabel,
  resultsLabel,
  footer,
  align = "left",
  className,
}: SwitcherPopoverProps) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState("");
  const [activeValue, setActiveValue] = useState<string | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const baseId = useId();
  const listId = `${baseId}-list`;
  const optionId = (value: string) => `${baseId}-opt-${value}`;
  const headerId = (index: number) => `${baseId}-group-${index}`;
  const motionAllowed = useMotionAllowed();

  const visible = useMemo(
    () =>
      options.filter((option) =>
        option.onlyWithoutQuery
          ? query.trim() === ""
          : matchesQuery(
              `${option.label} ${option.description ?? ""} ${option.keywords ?? ""}`,
              query,
            ),
      ),
    [options, query],
  );
  const activeIndex = Math.max(
    0,
    visible.findIndex((option) => option.value === activeValue),
  );
  const active = visible[activeIndex];

  const close = useCallback((refocus: boolean) => {
    setOpen(false);
    setQuery("");
    if (refocus) triggerRef.current?.focus();
  }, []);

  const openWith = (initialQuery: string) => {
    setQuery(initialQuery);
    setActiveValue(initialQuery === "" ? (selectedValue ?? null) : null);
    setOpen(true);
  };

  // Focus the search box on open; the caret goes after a character typed on the trigger.
  useEffect(() => {
    if (!open) return;
    const input = inputRef.current;
    input?.focus();
    input?.setSelectionRange(input.value.length, input.value.length);
    // Only on opening: later keystrokes must not move the caret.
  }, [open]);

  useEffect(() => {
    if (!open || !active) return;
    document.getElementById(optionId(active.value))?.scrollIntoView?.({ block: "nearest" });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, active?.value]);

  const pick = (value: string) => {
    onSelect(value);
    close(true);
  };

  const move = (step: number) => {
    if (visible.length === 0) return;
    const next = (activeIndex + step + visible.length) % visible.length;
    setActiveValue(visible[next].value);
  };

  const onTriggerKeyDown = (e: ReactKeyboardEvent<HTMLButtonElement>) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      if (!open) openWith("");
    } else if (e.key.length === 1 && e.key !== " " && !e.ctrlKey && !e.metaKey && !e.altKey) {
      // Type-to-search: the first character opens the list and starts the query.
      e.preventDefault();
      openWith(e.key);
    }
  };

  const jumpTo = (index: number) => {
    if (visible.length > 0) setActiveValue(visible[index].value);
  };

  const onInputKeyDown = (e: ReactKeyboardEvent<HTMLInputElement>) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      move(1);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      move(-1);
    } else if ((e.key === "Home" || e.key === "End") && (e.ctrlKey || query === "")) {
      // Inside typed text Home/End keep moving the caret; Ctrl+Home/End (or an empty box) jump.
      e.preventDefault();
      jumpTo(e.key === "Home" ? 0 : visible.length - 1);
    } else if (e.key === "Enter") {
      e.preventDefault();
      if (active) pick(active.value);
    }
  };

  // Escape from anywhere inside (search box, an option, the footer) closes and refocuses the trigger.
  const onRootKeyDown = (e: ReactKeyboardEvent<HTMLDivElement>) => {
    if (open && e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      close(true);
    }
  };

  // Consecutive options sharing a group are rendered under one labelled group.
  const sections: { group?: string; items: SwitcherOption[] }[] = [];
  for (const option of visible) {
    const last = sections[sections.length - 1];
    if (last && option.group !== undefined && last.group === option.group) last.items.push(option);
    else sections.push({ group: option.group, items: [option] });
  }

  const renderOption = (option: SwitcherOption) => {
    const isActive = option.value === active?.value;
    const isSelected = option.value === selectedValue;
    return (
      <div
        key={option.value}
        id={optionId(option.value)}
        role="option"
        aria-selected={isSelected}
        data-active={isActive || undefined}
        className="menu-item cursor-pointer"
        onMouseDown={(e) => e.preventDefault()}
        onMouseMove={() => !isActive && setActiveValue(option.value)}
        onClick={() => pick(option.value)}
      >
        {option.icon && <span className="shrink-0 inline-flex t3">{option.icon}</span>}
        <span className="min-w-0 flex-1">
          <span className="block truncate">{option.label}</span>
          {option.description && (
            <span className="block truncate xs t3 mono">{option.description}</span>
          )}
        </span>
        {option.hint && <span className="xs t3 shrink-0">{option.hint}</span>}
        {isSelected && <Check size={14} className="shrink-0" aria-hidden="true" />}
      </div>
    );
  };

  return (
    <div
      ref={rootRef}
      className={cn("relative inline-block", className)}
      onKeyDown={onRootKeyDown}
      onBlur={(e) => {
        // Focus left the popover (Tab past the footer, a click elsewhere): close it quietly.
        if (open && !rootRef.current?.contains(e.relatedTarget as Node | null)) close(false);
      }}
    >
      <button
        ref={triggerRef}
        type="button"
        className={triggerClassName}
        title={triggerTitle}
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-controls={open ? listId : undefined}
        onClick={() => (open ? close(false) : openWith(""))}
        onKeyDown={onTriggerKeyDown}
      >
        <span className="sr">{triggerPrefix}</span> {triggerContent}
      </button>

      {/* Mounted before it is used, so the first announcement is not lost. */}
      <p className="sr" role="status" aria-live="polite">
        {open ? resultsLabel(visible.length) : ""}
      </p>

      {open && (
        <div
          className={cn(
            "menu absolute z-50 top-[calc(100%+6px)] w-[min(20rem,calc(100vw-1.5rem))] p-0",
            align === "right" ? "right-0" : "left-0",
          )}
          style={motionAllowed ? undefined : { animation: "none" }}
        >
          <div className="p-1.5 border-b border-border-default">
            <div className="search min-w-0 w-full">
              <Search size={14} aria-hidden="true" />
              <input
                ref={inputRef}
                type="text"
                role="combobox"
                aria-label={label}
                aria-expanded="true"
                aria-controls={listId}
                aria-autocomplete="list"
                aria-activedescendant={active ? optionId(active.value) : undefined}
                autoComplete="off"
                spellCheck={false}
                placeholder={searchPlaceholder}
                value={query}
                onChange={(e) => {
                  setQuery(e.target.value);
                  setActiveValue(null);
                }}
                onKeyDown={onInputKeyDown}
              />
            </div>
          </div>

          <div
            ref={listRef}
            id={listId}
            role="listbox"
            aria-label={label}
            hidden={visible.length === 0}
            className="max-h-72 overflow-y-auto p-1"
          >
            {sections.map((section, index) =>
              section.group === undefined ? (
                section.items.map(renderOption)
              ) : (
                <div
                  key={`${section.group}-${index}`}
                  role="group"
                  aria-labelledby={headerId(index)}
                >
                  <p id={headerId(index)} className="menu-label">
                    {section.group}
                  </p>
                  {section.items.map(renderOption)}
                </div>
              ),
            )}
          </div>
          {visible.length === 0 && <p className="px-3 py-4 small t3 text-center">{emptyLabel}</p>}

          {footer && (
            <div
              className="border-t border-border-default p-1"
              onClick={(e) => {
                // Refocus the trigger first, so a dialog the action opens returns focus there.
                if ((e.target as HTMLElement).closest("button, a")) close(true);
              }}
            >
              {footer}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
