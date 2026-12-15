"use client";

import { useEffect, useId, useState } from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm, useWatch } from "react-hook-form";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { getApiErrorSuggestion } from "@/shared/api/errors";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { workspaceErrorCode, workspaceErrorMessage } from "../lib/errors";
import { namedSlugSchema, NAME_MAX_LENGTH, type NamedSlugValues } from "../lib/schemas";
import { slugFromName } from "../lib/slug";
import { SlugField } from "./SlugField";

interface NamedSlugFormProps {
  /** Existing values: an edit form. Without them the slug follows the name until it is typed. */
  initial?: NamedSlugValues;
  /** Labels and texts that differ between workspace and project. */
  copy: {
    nameLabel: string;
    namePlaceholder?: string;
    slugLabel: string;
    /** Address the slug gives, shown under the input. */
    slugHint: (slug: string) => string;
    submit: string;
    /** Said when an existing slug is edited: what breaks. */
    slugChangeWarning?: string;
  };
  /** Sends the values; rejects with the API error, which this form turns into field messages. */
  onSubmit: (values: NamedSlugValues) => Promise<unknown>;
  onCancel?: () => void;
  /** Nothing is editable (a member looking at settings only owners and admins change). */
  readOnly?: boolean;
  /** Reason shown when read-only. */
  readOnlyNote?: string;
}

/**
 * Name and slug of a workspace or project: one form for creating (the slug is made from the
 * name until the user types one) and editing (a warning when the slug changes). It validates
 * like the backend, and turns SLUG_TAKEN into a message with the free alternative.
 */
export function NamedSlugForm({
  initial,
  copy,
  onSubmit,
  onCancel,
  readOnly = false,
  readOnlyNote,
}: NamedSlugFormProps) {
  const t = useTranslations("workspaces.form");
  const tCommon = useTranslations("common");
  const v = useValidationMessage();
  const formId = useId();
  const [suggestion, setSuggestion] = useState<string | undefined>();
  const [slugTyped, setSlugTyped] = useState(initial !== undefined);

  const {
    register,
    handleSubmit,
    control,
    setValue,
    setError,
    clearErrors,
    reset,
    formState: { errors, isSubmitting, isDirty },
  } = useForm<NamedSlugValues>({
    resolver: zodResolver(namedSlugSchema),
    defaultValues: initial ?? { name: "", slug: "" },
    mode: "onTouched",
  });

  // After a save the parent hands in the new stored values: they become the baseline.
  useEffect(() => {
    if (initial) reset(initial);
  }, [initial?.name, initial?.slug]); // eslint-disable-line react-hooks/exhaustive-deps

  const name = useWatch({ control, name: "name" });
  const slug = useWatch({ control, name: "slug" });
  useEffect(() => {
    if (!slugTyped) setValue("slug", slugFromName(name));
  }, [name, slugTyped, setValue]);

  const slugChanged = initial !== undefined && slug.trim() !== initial.slug;

  const useSuggestion = (value: string) => {
    setSlugTyped(true);
    setSuggestion(undefined);
    clearErrors("slug");
    setValue("slug", value, { shouldDirty: true, shouldValidate: true });
  };

  const submit = handleSubmit(async (values) => {
    setSuggestion(undefined);
    try {
      await onSubmit({ name: values.name.trim(), slug: values.slug.trim() });
    } catch (error) {
      const code = workspaceErrorCode(error);
      if (code === "SLUG_TAKEN" || code === "INVALID_SLUG" || code === "RESERVED_SLUG") {
        setError(
          "slug",
          {
            message: workspaceErrorMessage(
              error,
              {
                SLUG_TAKEN: t("errors.slugTaken", { slug: values.slug }),
                INVALID_SLUG: v("slugInvalid"),
                RESERVED_SLUG: v("slugReserved"),
              },
              t("errors.generic"),
            ),
          },
          { shouldFocus: true },
        );
        setSuggestion(getApiErrorSuggestion(error));
      } else {
        toast.error(workspaceErrorMessage(error, {}, t("errors.generic")));
      }
    }
  });

  return (
    <form id={formId} noValidate onSubmit={submit} className="stack gap-4">
      <Input
        label={copy.nameLabel}
        placeholder={copy.namePlaceholder}
        error={v(errors.name?.message)}
        maxLength={NAME_MAX_LENGTH + 20}
        autoComplete="off"
        disabled={readOnly}
        autoFocus={!readOnly && initial === undefined}
        {...register("name")}
      />

      <SlugField
        label={copy.slugLabel}
        hint={copy.slugHint(slug.trim() || "…")}
        error={v(errors.slug?.message)}
        suggestion={suggestion}
        onUseSuggestion={useSuggestion}
        disabled={readOnly}
        register={register("slug", {
          onChange: (e: { target: { value: string } }) => {
            // Clearing the field gives the slug back to the name.
            setSlugTyped(e.target.value !== "");
            setSuggestion(undefined);
          },
        })}
      />

      {slugChanged && copy.slugChangeWarning && !errors.slug && (
        <p className="banner c-warn xs" role="note">
          <AlertTriangle size={14} aria-hidden="true" />
          <span>{copy.slugChangeWarning}</span>
        </p>
      )}

      {readOnly ? (
        readOnlyNote && <p className="xs t3">{readOnlyNote}</p>
      ) : (
        <div className="flex justify-end gap-2 pt-1">
          {onCancel && (
            <Button variant="secondary" onClick={onCancel} disabled={isSubmitting}>
              {tCommon("cancel")}
            </Button>
          )}
          <Button
            type="submit"
            variant="primary"
            loading={isSubmitting}
            disabled={initial !== undefined && !isDirty}
          >
            {copy.submit}
          </Button>
        </div>
      )}
    </form>
  );
}
