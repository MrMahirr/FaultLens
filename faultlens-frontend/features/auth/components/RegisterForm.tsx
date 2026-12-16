"use client";

import { useState } from "react";
import Link from "next/link";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useLocale, useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, UserPlus } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { hasExplicitLocale } from "@/shared/lib/locale";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { useRegisterMutation } from "@/features/auth/api/useAuthMutation";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";
import { AccountTypePicker } from "@/features/auth/components/AccountTypePicker";
import { AuthDivider } from "@/features/auth/components/AuthDivider";
import { GoogleButton } from "@/features/auth/components/GoogleButton";
import { PasswordStrength } from "@/features/auth/components/PasswordStrength";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { CheckEmailPanel } from "@/features/auth/components/CheckEmailPanel";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  isReservedUsername,
  USERNAME_PATTERN,
  utf8ByteLength,
} from "@/features/auth/lib/validation";
import type { WorkspaceType } from "@/features/workspaces/types/workspace.types";

/* ── Validation Schema (messages are "validation" keys) ────── */

const registerSchema = z
  .object({
    accountType: z.enum(["PERSONAL", "COMPANY"]),
    workspaceName: z.string().trim().max(100, "max100"),
    username: z
      .string()
      .trim()
      .min(1, "usernameRequired")
      .transform((val) => val.toLowerCase())
      .refine((val) => USERNAME_PATTERN.test(val), "usernameInvalid")
      .refine((val) => !isReservedUsername(val), "usernameReserved"),
    email: z.string().trim().email("emailInvalid"),
    password: z
      .string()
      .min(MIN_PASSWORD_LENGTH, "passwordMin")
      .refine((val) => utf8ByteLength(val) <= MAX_PASSWORD_BYTES, "passwordMaxBytes"),
    confirmPassword: z.string(),
  })
  .refine((data) => data.password === data.confirmPassword, {
    message: "passwordMismatch",
    path: ["confirmPassword"],
  })
  .superRefine((data, ctx) => {
    if (data.accountType === "COMPANY" && data.workspaceName.length < 2) {
      ctx.addIssue({
        code: "custom",
        path: ["workspaceName"],
        message: data.workspaceName.length === 0 ? "workspaceNameRequired" : "workspaceNameMin",
      });
    } else if (
      data.accountType === "PERSONAL" &&
      data.workspaceName.length > 0 &&
      data.workspaceName.length < 2
    ) {
      ctx.addIssue({
        code: "custom",
        path: ["workspaceName"],
        message: "workspaceNameMin",
      });
    }
  });

type RegisterFormData = z.infer<typeof registerSchema>;

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

/* ── Component ─────────────────────────────────────────────── */

function RegisterForm() {
  const t = useTranslations("auth.register");
  const locale = useLocale();
  const v = useValidationMessage();
  const motionAllowed = useMotionAllowed();
  const mutation = useRegisterMutation();
  const { data: authConfig } = useAuthConfig();
  const [submittedEmail, setSubmittedEmail] = useState<string | null>(null);
  const [formBannerError, setFormBannerError] = useState<string | null>(null);

  const {
    register,
    control,
    setValue,
    setError,
    clearErrors,
    handleSubmit,
    formState: { errors },
  } = useForm<RegisterFormData>({
    resolver: zodResolver(registerSchema),
    defaultValues: {
      accountType: "PERSONAL",
      workspaceName: "",
      username: "",
      email: "",
      password: "",
      confirmPassword: "",
    },
  });

  const [accountType, password = ""] = useWatch({
    control,
    name: ["accountType", "password"],
  });

  const handleAccountTypeChange = (next: WorkspaceType) => {
    setValue("accountType", next, { shouldDirty: true });
    clearErrors("workspaceName");
  };

  const onSubmit = (data: RegisterFormData) => {
    setFormBannerError(null);
    mutation.mutate(
      {
        username: data.username,
        email: data.email.toLowerCase(),
        password: data.password,
        accountType: data.accountType,
        workspaceName: data.workspaceName || undefined,
        // Only a language the user picked on this device is a choice; otherwise the instance language applies.
        ...(hasExplicitLocale() ? { locale: locale === "en" ? "en" : "tr" } : {}),
      },
      {
        onSuccess: () => {
          setSubmittedEmail(data.email.toLowerCase());
        },
        onError: (error) => {
          const code = getApiErrorCode(error);
          if (code === "USERNAME_TAKEN") {
            setError(
              "username",
              { type: "server", message: t("errors.usernameTaken") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "RESERVED_USERNAME") {
            setError(
              "username",
              { type: "server", message: t("errors.reservedUsername") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "PASSWORD_TOO_LONG") {
            setError(
              "password",
              { type: "server", message: t("errors.passwordTooLong") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "RATE_LIMITED") {
            setFormBannerError(t("errors.rateLimited"));
            return;
          }
          if (code === "REGISTRATION_DISABLED") {
            setFormBannerError(t("errors.disabled"));
            return;
          }
          setFormBannerError(getApiErrorMessage(error, t("errors.failed")));
        },
      },
    );
  };

  const formatFieldError = (fieldError?: { type?: string; message?: string }) => {
    if (!fieldError?.message) return undefined;
    return fieldError.type === "server" ? fieldError.message : v(fieldError.message);
  };

  const motionProps = motionAllowed
    ? {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -4 },
        transition: TRANSITION,
      }
    : {
        initial: false as const,
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 1, y: 0 },
        transition: { duration: 0 },
      };

  return (
    <AnimatePresence mode="wait">
      {submittedEmail ? (
        <motion.div key="check-email" {...motionProps}>
          <CheckEmailPanel email={submittedEmail} />
        </motion.div>
      ) : (
        <motion.div key="register-form" className="stack gap-6" {...motionProps}>
          <div>
            <AuthHeading focusOnMount={false}>{t("title")}</AuthHeading>
            <p className="small t3 mt-1.5">{t("subtitle")}</p>
          </div>

          <form onSubmit={handleSubmit(onSubmit)} className="stack gap-4" noValidate>
            <AccountTypePicker
              value={accountType}
              onChange={handleAccountTypeChange}
              disabled={mutation.isPending}
            />

            <Input
              label={
                accountType === "COMPANY"
                  ? t("workspaceName.companyLabel")
                  : t("workspaceName.personalLabel")
              }
              placeholder={
                accountType === "COMPANY"
                  ? t("workspaceName.companyPlaceholder")
                  : t("workspaceName.personalPlaceholder")
              }
              hint={accountType === "PERSONAL" ? t("workspaceName.personalHint") : undefined}
              autoComplete={accountType === "COMPANY" ? "organization" : "off"}
              required={accountType === "COMPANY"}
              error={formatFieldError(errors.workspaceName)}
              {...register("workspaceName")}
            />

            <Input
              label={t("username")}
              hint={t("usernameHint")}
              autoComplete="username"
              autoCapitalize="none"
              spellCheck={false}
              required
              error={formatFieldError(errors.username)}
              {...register("username")}
            />

            <Input
              label={t("email")}
              type="email"
              autoComplete="email"
              autoCapitalize="none"
              spellCheck={false}
              required
              error={formatFieldError(errors.email)}
              {...register("email")}
            />

            <div className="stack gap-2">
              <PasswordInput
                label={t("password")}
                autoComplete="new-password"
                aria-describedby="register-password-rules"
                required
                error={formatFieldError(errors.password)}
                {...register("password")}
              />
              <PasswordStrength id="register-password-rules" password={password} />
            </div>

            <PasswordInput
              label={t("confirmPassword")}
              autoComplete="new-password"
              required
              error={formatFieldError(errors.confirmPassword)}
              {...register("confirmPassword")}
            />

            {formBannerError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{formBannerError}</p>
              </div>
            )}

            <Button
              type="submit"
              variant="primary"
              size="lg"
              fullWidth
              loading={mutation.isPending}
              icon={<UserPlus size={16} aria-hidden="true" />}
            >
              {t("submit")}
            </Button>

            {authConfig?.googleEnabled && (
              <motion.div
                className="stack gap-3"
                initial={motionAllowed ? { opacity: 0, y: 4 } : false}
                animate={{ opacity: 1, y: 0 }}
                transition={
                  motionAllowed ? { duration: 0.18, ease: [0.2, 0, 0, 1] } : { duration: 0 }
                }
              >
                <AuthDivider />
                <GoogleButton disabled={mutation.isPending} />
              </motion.div>
            )}

            <p className="xs t3 text-center">
              {t("hasAccount")}{" "}
              <Link href="/login" className="link">
                {t("loginLink")}
              </Link>
            </p>
          </form>
        </motion.div>
      )}
    </AnimatePresence>
  );
}

export { RegisterForm };
