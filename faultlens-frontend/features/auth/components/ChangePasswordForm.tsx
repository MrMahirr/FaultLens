"use client";

import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useTranslations } from "next-intl";
import { AlertTriangle, KeyRound } from "lucide-react";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { useChangePasswordMutation } from "@/features/auth/api/useAuthMutation";
import { PasswordStrength } from "@/features/auth/components/PasswordStrength";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  utf8ByteLength,
} from "@/features/auth/lib/validation";

/* ── Validation Schema (messages are "validation" keys) ────── */

const changePasswordSchema = z
  .object({
    currentPassword: z.string().min(1, "currentPasswordRequired"),
    newPassword: z
      .string()
      .min(MIN_PASSWORD_LENGTH, "newPasswordMin")
      .refine((value) => utf8ByteLength(value) <= MAX_PASSWORD_BYTES, "passwordMaxBytes"),
    confirmPassword: z.string(),
  })
  .refine((data) => data.newPassword === data.confirmPassword, {
    message: "passwordMismatch",
    path: ["confirmPassword"],
  })
  .refine((data) => data.newPassword !== data.currentPassword, {
    message: "passwordSame",
    path: ["newPassword"],
  });

type ChangePasswordFormData = z.infer<typeof changePasswordSchema>;

/* ── Component ─────────────────────────────────────────────── */

interface ChangePasswordFormProps {
  onSuccess: () => void;
  /** Optional username for password-manager pairing inside account settings. */
  username?: string;
  /** Full-width primary CTA (default true, used on the dedicated /change-password page). */
  fullWidth?: boolean;
  /** Button size (default "lg" on standalone auth page, "md" inside settings cards). */
  submitSize?: "sm" | "md" | "lg";
}

function ChangePasswordForm({
  onSuccess,
  username,
  fullWidth = true,
  submitSize = "lg",
}: ChangePasswordFormProps) {
  const t = useTranslations("auth.changePassword");
  const v = useValidationMessage();
  const mutation = useChangePasswordMutation();

  const {
    register,
    control,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<ChangePasswordFormData>({
    resolver: zodResolver(changePasswordSchema),
    defaultValues: { currentPassword: "", newPassword: "", confirmPassword: "" },
  });

  const [current = "", next = ""] = useWatch({ control, name: ["currentPassword", "newPassword"] });

  const onSubmit = ({ currentPassword, newPassword }: ChangePasswordFormData) => {
    mutation.mutate(
      { currentPassword, newPassword },
      {
        onSuccess: () => {
          reset();
          onSuccess();
        },
      },
    );
  };

  const submitError = (() => {
    const code = getApiErrorCode(mutation.error);
    if (code === "INVALID_CURRENT_PASSWORD") return t("errors.invalidCurrent");
    if (code === "PASSWORD_REUSED") return v("passwordSame");
    if (code === "PASSWORD_TOO_LONG") return t("errors.passwordTooLong");
    if (code === "LOGIN_LOCKED") return t("errors.locked");
    return getApiErrorMessage(mutation.error, t("errors.failed"));
  })();

  return (
    <form onSubmit={handleSubmit(onSubmit)} className="stack gap-4" noValidate>
      {username && <input type="text" autoComplete="username" value={username} readOnly hidden />}
      <PasswordInput
        label={t("current")}
        autoComplete="current-password"
        error={v(errors.currentPassword?.message)}
        {...register("currentPassword")}
      />

      <div className="stack gap-2">
        <PasswordInput
          label={t("new")}
          autoComplete="new-password"
          aria-describedby="change-password-rules"
          error={v(errors.newPassword?.message)}
          {...register("newPassword")}
        />
        <PasswordStrength id="change-password-rules" password={next} currentPassword={current} />
      </div>

      <PasswordInput
        label={t("confirm")}
        autoComplete="new-password"
        error={v(errors.confirmPassword?.message)}
        {...register("confirmPassword")}
      />

      {mutation.isError && (
        <div className="banner c-crit" role="alert">
          <AlertTriangle size={14} aria-hidden="true" />
          <p>{submitError}</p>
        </div>
      )}

      <div>
        <Button
          type="submit"
          variant="primary"
          size={submitSize}
          fullWidth={fullWidth}
          loading={mutation.isPending}
          icon={<KeyRound size={16} aria-hidden="true" />}
        >
          {t("submit")}
        </Button>
      </div>
    </form>
  );
}

export { ChangePasswordForm };
