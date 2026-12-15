"use client";

import { useId } from "react";
import type { UseFormRegisterReturn } from "react-hook-form";
import { useTranslations } from "next-intl";
import { Lightbulb } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";

interface SlugFieldProps {
  label: string;
  /** What the slug becomes in an address, e.g. "/w/acme-labs". */
  hint: string;
  register: UseFormRegisterReturn;
  error?: string;
  /** Free alternative the server offered for a taken slug. */
  suggestion?: string;
  onUseSuggestion?: (slug: string) => void;
  disabled?: boolean;
}

/** The slug input of the workspace and project forms, with the one-click "use acme-2". */
export function SlugField({
  label,
  hint,
  register,
  error,
  suggestion,
  onUseSuggestion,
  disabled,
}: SlugFieldProps) {
  const t = useTranslations("workspaces.form");
  const suggestionId = useId();
  const hasSuggestion = Boolean(suggestion && onUseSuggestion);
  return (
    <div className="stack gap-1.5">
      <Input
        label={label}
        hint={hint}
        error={error}
        disabled={disabled}
        autoComplete="off"
        autoCapitalize="none"
        spellCheck={false}
        className="mono"
        aria-describedby={hasSuggestion ? suggestionId : undefined}
        {...register}
      />
      {/* Always mounted so that the suggestion is announced when it appears. */}
      <p id={suggestionId} className="sr" role="status" aria-live="polite">
        {hasSuggestion ? t("suggestionAvailable", { slug: suggestion ?? "" }) : ""}
      </p>
      {suggestion && onUseSuggestion && (
        <button
          type="button"
          className="btn btn-sm btn-ghost self-start gap-1.5"
          onClick={() => onUseSuggestion(suggestion)}
        >
          <Lightbulb size={13} aria-hidden="true" />
          {t("useSuggestion", { slug: suggestion })}
        </button>
      )}
    </div>
  );
}
