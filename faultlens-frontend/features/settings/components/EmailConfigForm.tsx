"use client";

import type { ReactNode } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { Button } from "@/shared/components/ui/Button";
import { apiClient } from "@/shared/api/client";
import { Endpoints } from "@/shared/api/endpoints";
import { useTestNotificationError } from "../hooks/useTestNotificationError";
import type { EmailStatus } from "../hooks/useNotificationSettings";

/**
 * Alarm e-mails are sent by the server over SMTP to the profile address (P07). Nothing to
 * configure per user except that address; the test goes to it as well.
 */
export function EmailConfigForm({ email, emailAvailable, emailVerified }: EmailStatus) {
  const t = useTranslations("settings.notifications.email");
  const testError = useTestNotificationError();

  const handleTest = async () => {
    try {
      await apiClient.post(Endpoints.SETTINGS.TEST.EMAIL);
      toast.success(t("testSent"));
    } catch (err) {
      toast.error(testError(err, t("testFailed")));
    }
  };

  if (!emailAvailable) {
    return (
      <p className="banner c-warn small">
        <span>
          {t.rich("noSmtp", { code: (chunks) => <code className="mono">{chunks}</code> })}
        </span>
      </p>
    );
  }

  const bold = (chunks: ReactNode) => <b className="text-text-primary">{chunks}</b>;
  const accountLink = (chunks: ReactNode) => (
    <Link href="/account?tab=account" className="link">
      {chunks}
    </Link>
  );

  return (
    <div className="between">
      {email && !emailVerified ? (
        <p className="banner c-warn small">
          <span>{t.rich("unverified", { email, b: bold, link: accountLink })}</span>
        </p>
      ) : (
        <p className="small t2">
          {email
            ? t.rich("target", { email, b: bold })
            : t.rich("noAddress", { link: accountLink })}
        </p>
      )}
      <Button
        variant="secondary"
        size="sm"
        onClick={handleTest}
        disabled={!email || !emailVerified}
      >
        {t("test")}
      </Button>
    </div>
  );
}
