"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { AlertTriangle, Lock, RefreshCw } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { Skeleton } from "@/shared/components/ui/Skeleton";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { RegisterForm } from "@/features/auth/components/RegisterForm";

export default function RegisterPage() {
  const t = useTranslations("auth.register");
  const { data: config, isLoading, isError, refetch, isFetching } = useAuthConfig();

  if (isLoading) {
    return (
      <div className="stack gap-4" role="status" aria-busy="true">
        <span className="sr">{t("loading")}</span>
        <Skeleton className="h-8 w-44" />
        <Skeleton className="h-4 w-64" />
        <Skeleton className="h-20 w-full" />
        <Skeleton className="h-10 w-full" />
        <Skeleton className="h-10 w-full" />
      </div>
    );
  }

  // The configuration could not be read: that is a (retryable) failure, not "registration closed".
  if (isError) {
    return (
      <div className="stack gap-5">
        <div className="stack gap-2">
          <span
            className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-text-muted"
            aria-hidden="true"
          >
            <AlertTriangle size={18} />
          </span>
          <AuthHeading>{t("configError.title")}</AuthHeading>
          <p className="small t3">{t("configError.description")}</p>
        </div>
        <Button
          type="button"
          variant="primary"
          size="lg"
          fullWidth
          loading={isFetching}
          icon={<RefreshCw size={15} aria-hidden="true" />}
          onClick={() => void refetch()}
        >
          {t("configError.retry")}
        </Button>
        <Link href="/login" className="link xs text-center">
          {t("disabled.backToLogin")}
        </Link>
      </div>
    );
  }

  if (!config?.registrationEnabled) {
    return (
      <div className="stack gap-5">
        <div className="stack gap-2">
          <span
            className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-text-muted"
            aria-hidden="true"
          >
            <Lock size={18} />
          </span>
          <AuthHeading>{t("disabled.title")}</AuthHeading>
          <p className="small t3">{t("disabled.description")}</p>
        </div>
        <Link href="/login" className="btn btn-primary w-full justify-center">
          {t("disabled.backToLogin")}
        </Link>
      </div>
    );
  }

  return <RegisterForm />;
}
