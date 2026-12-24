"use client";

import { useState } from "react";
import Link from "next/link";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm, useWatch } from "react-hook-form";
import { useLocale, useTranslations } from "next-intl";
import { z } from "zod";
import { UserPlus } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { hasExplicitLocale } from "@/shared/lib/locale";
import { PasswordStrength } from "@/features/auth/components/PasswordStrength";
import {
  newPasswordSchema,
  passwordsMatch,
  passwordsMismatch,
  usernameSchema,
} from "@/features/auth/lib/credentialSchemas";
import type { LoginResponse } from "@/features/auth/api/authApi";
import { useRegisterInvited } from "../api/useInvitationLink";
import { describeMemberError } from "../lib/errors";
import { MemberErrorBanner } from "./MemberErrorBanner";

/** Messages are keys of the "validation" namespace. */
const schema = z
  .object({
    username: usernameSchema,
    password: newPasswordSchema,
    confirmPassword: z.string(),
  })
  .refine(passwordsMatch, passwordsMismatch);
type Values = z.input<typeof schema>;

interface InviteRegisterFormProps {
  token: string;
  /** The invited address (masked) and the workspace, said in the form's introduction. */
  emailMasked: string;
  /** Called with the new account's session once it exists; the caller signs it in. */
  onRegistered: (session: LoginResponse) => void;
  /**
   * Called with every failure before the form says anything itself: returns true when it was the
   * end of this screen (the link died, the address has an account now) and the caller moves on.
   */
  onFailed: (error: unknown) => boolean;
}

/**
 * An invited address without an account makes one here: a username and a password. The e-mail is the
 * invited one and counts as verified (the link proved it). Sent without any Authorization header.
 */
export function InviteRegisterForm({
  token,
  emailMasked,
  onRegistered,
  onFailed,
}: InviteRegisterFormProps) {
  const t = useTranslations("members.invitePage.register");
  const tErrors = useTranslations("members.errors");
  const v = useValidationMessage();
  const locale = useLocale();
  const register = useRegisterInvited(token);
  const [failure, setFailure] = useState<unknown>(null);

  const {
    register: field,
    handleSubmit,
    control,
    setError,
    formState: { errors },
  } = useForm<Values>({
    resolver: zodResolver(schema),
    defaultValues: { username: "", password: "", confirmPassword: "" },
  });
  const password = useWatch({ control, name: "password" }) ?? "";

  const submit = handleSubmit(async (values) => {
    setFailure(null);
    try {
      const session = await register.mutateAsync({
        username: values.username.trim().toLowerCase(),
        password: values.password,
        // Only a language chosen on this device is a choice; otherwise the installation's applies.
        ...(hasExplicitLocale() ? { locale: locale === "en" ? "en" : "tr" } : {}),
      });
      register.reset();
      onRegistered(session);
    } catch (error) {
      // The variables carried the password: do not keep the failed mutation for it either.
      register.reset();
      if (onFailed(error)) return;
      const info = describeMemberError(error, { invitee: true });
      const message = tErrors(info.key, info.values);
      if (
        info.code === "USERNAME_TAKEN" ||
        info.code === "INVALID_USERNAME" ||
        info.code === "RESERVED_USERNAME"
      ) {
        setError("username", { type: "server", message }, { shouldFocus: true });
      } else if (info.code === "PASSWORD_TOO_SHORT" || info.code === "PASSWORD_TOO_LONG") {
        setError("password", { type: "server", message }, { shouldFocus: true });
      } else {
        setFailure(error);
      }
    }
  });

  const message = (error?: { type?: string; message?: string }) =>
    !error?.message ? undefined : error.type === "server" ? error.message : v(error.message);

  return (
    <form
      onSubmit={submit}
      noValidate
      className="stack gap-4"
      aria-labelledby="invite-register-title"
    >
      <div className="stack gap-1">
        <h2 id="invite-register-title" className="h3">
          {t("title")}
        </h2>
        <p className="small t3">{t("description", { email: emailMasked })}</p>
      </div>

      <Input
        label={t("username")}
        hint={t("usernameHint")}
        autoComplete="username"
        autoCapitalize="none"
        spellCheck={false}
        required
        error={message(errors.username)}
        {...field("username")}
      />
      <div className="stack gap-2">
        <PasswordInput
          label={t("password")}
          autoComplete="new-password"
          aria-describedby="invite-password-rules"
          required
          error={message(errors.password)}
          {...field("password")}
        />
        <PasswordStrength id="invite-password-rules" password={password} />
      </div>
      <PasswordInput
        label={t("confirmPassword")}
        autoComplete="new-password"
        required
        error={message(errors.confirmPassword)}
        {...field("confirmPassword")}
      />

      <MemberErrorBanner error={failure} onRetry={() => void submit()} invitee />

      <Button
        type="submit"
        variant="primary"
        size="lg"
        fullWidth
        loading={register.isPending}
        icon={<UserPlus size={16} aria-hidden="true" />}
      >
        {register.isPending ? t("registering") : t("submit")}
      </Button>

      <p className="xs t3 text-center">
        {t("alreadyHave")}{" "}
        <Link href="/login" className="link">
          {t("signInInstead")}
        </Link>
      </p>
    </form>
  );
}
