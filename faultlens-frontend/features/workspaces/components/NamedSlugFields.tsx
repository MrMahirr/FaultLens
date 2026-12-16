"use client";

import { useState, type ReactNode } from "react";
import type {
  Control,
  FieldPath,
  FieldValues,
  PathValue,
  UseFormClearErrors,
  UseFormGetValues,
  UseFormRegister,
  UseFormSetValue,
} from "react-hook-form";
import { useWatch } from "react-hook-form";
import { AlertTriangle } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { NAME_MAX_LENGTH } from "../lib/schemas";
import { slugFromName } from "../lib/slug";
import { SlugField } from "./SlugField";

interface NamedSlugFieldsProps<TValues extends FieldValues> {
  control: Control<TValues>;
  register: UseFormRegister<TValues>;
  getValues: UseFormGetValues<TValues>;
  setValue: UseFormSetValue<TValues>;
  clearErrors: UseFormClearErrors<TValues>;
  nameField: FieldPath<TValues>;
  slugField: FieldPath<TValues>;
  initialName: string;
  /** Lock the slug from ever auto-following the name (used by edit forms in settings). */
  lockSlugInitially?: boolean;
  /** When true, clearing the slug input reattaches auto-generation from the name (create forms). */
  reattachSlugOnClear?: boolean;
  nameLabel: string;
  namePlaceholder?: string;
  nameError?: string;
  nameRequired?: boolean;
  autoFocusName?: boolean;
  slugLabel: string;
  slugHint: (slug: string) => string;
  slugError?: string;
  suggestion?: string;
  onClearSuggestion?: () => void;
  slugChangeWarning?: string;
  showSlugChangeWarning?: boolean;
  disabled?: boolean;
  /** Optional fieldset legend; when provided the pair renders inside a titled section. */
  legend?: ReactNode;
}

/**
 * Reusable name + slug field pair shared by `NamedSlugForm` and `OnboardingForm`.
 *
 * The slug follows name edits ONLY while the slug field is untouched AND its current value still
 * equals `slugFromName(previousName)`. Existing custom slugs or manually edited slugs are never
 * silently overwritten.
 */
export function NamedSlugFields<TValues extends FieldValues>({
  control,
  register,
  getValues,
  setValue,
  clearErrors,
  nameField,
  slugField,
  initialName,
  lockSlugInitially = false,
  reattachSlugOnClear = false,
  nameLabel,
  namePlaceholder,
  nameError,
  nameRequired,
  autoFocusName,
  slugLabel,
  slugHint,
  slugError,
  suggestion,
  onClearSuggestion,
  slugChangeWarning,
  showSlugChangeWarning = false,
  disabled = false,
  legend,
}: NamedSlugFieldsProps<TValues>) {
  const [prevName, setPrevName] = useState(initialName);
  const [slugTouched, setSlugTouched] = useState(lockSlugInitially);

  const watchedSlug = useWatch({ control, name: slugField });
  const slugDisplay = (typeof watchedSlug === "string" ? watchedSlug : "").trim() || "…";

  const handleUseSuggestion = (value: string) => {
    setSlugTouched(true);
    onClearSuggestion?.();
    clearErrors(slugField);
    setValue(slugField, value as PathValue<TValues, FieldPath<TValues>>, {
      shouldDirty: true,
      shouldValidate: true,
    });
  };

  const nameRegister = register(nameField, {
    onChange: (event: { target: { value: string } }) => {
      const nextName = event.target.value;
      const currentSlug = String(getValues(slugField) ?? "");
      const canFollow =
        currentSlug === slugFromName(prevName) || (reattachSlugOnClear && currentSlug === "");
      if (!slugTouched && canFollow) {
        setValue(slugField, slugFromName(nextName) as PathValue<TValues, FieldPath<TValues>>);
      }
      setPrevName(nextName);
    },
  });

  const slugRegister = register(slugField, {
    onChange: (event: { target: { value: string } }) => {
      const cleared = event.target.value === "";
      if (reattachSlugOnClear && cleared) {
        setSlugTouched(false);
        const currentName = String(getValues(nameField) ?? "");
        setValue(slugField, slugFromName(currentName) as PathValue<TValues, FieldPath<TValues>>);
      } else {
        setSlugTouched(true);
      }
      onClearSuggestion?.();
    },
  });

  const fields = (
    <>
      <Input
        label={nameLabel}
        placeholder={namePlaceholder}
        error={nameError}
        maxLength={NAME_MAX_LENGTH + 20}
        autoComplete="off"
        disabled={disabled}
        required={nameRequired}
        autoFocus={autoFocusName}
        {...nameRegister}
      />

      <SlugField
        label={slugLabel}
        hint={slugHint(slugDisplay)}
        error={slugError}
        suggestion={suggestion}
        onUseSuggestion={handleUseSuggestion}
        disabled={disabled}
        register={slugRegister}
      />

      {showSlugChangeWarning && slugChangeWarning && !slugError && (
        <p className="banner c-warn xs" role="note">
          <AlertTriangle size={14} aria-hidden="true" />
          <span>{slugChangeWarning}</span>
        </p>
      )}
    </>
  );

  if (!legend) return fields;

  return (
    <fieldset className="stack gap-3 pt-4 border-t border-[var(--line)] m-0 p-0 border-x-0 border-b-0">
      <legend className="eyebrow row gap-1.5 mb-1">{legend}</legend>
      {fields}
    </fieldset>
  );
}
