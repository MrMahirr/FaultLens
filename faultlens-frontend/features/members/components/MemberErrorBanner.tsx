"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";
import { AlertTriangle, RefreshCw } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { describeMemberError } from "../lib/errors";

interface MemberErrorBannerProps {
  /** The error of a failed call; nothing is shown without one. */
  error: unknown;
  /** Tries the same call again; offered only where the error says a retry can work. */
  onRetry?: () => void;
  /** The invited person is reading it (accepting or registering), not a manager. */
  invitee?: boolean;
}

/**
 * Says why a member or invitation call failed, in our own words (never the server's): a retry
 * button for CONCURRENT_CHANGE, a link to the account page for EMAIL_NOT_VERIFIED, the wait for
 * RATE_LIMITED. An unknown code gets the generic text.
 */
export function MemberErrorBanner({ error, onRetry, invitee }: MemberErrorBannerProps) {
  const t = useTranslations("members.errors");
  if (error === null || error === undefined) return null;
  const info = describeMemberError(error, { invitee });

  return (
    <div className="banner c-crit" role="alert">
      <AlertTriangle size={14} aria-hidden="true" />
      <div className="stack gap-2 min-w-0">
        <p>{t(info.key, info.values)}</p>
        {info.retryable && onRetry && (
          <div>
            <Button
              variant="secondary"
              size="sm"
              icon={<RefreshCw size={13} aria-hidden="true" />}
              onClick={onRetry}
            >
              {t("retry")}
            </Button>
          </div>
        )}
        {info.needsVerifiedEmail && (
          <Link href="/account?tab=account" className="link xs">
            {t("verifyEmailLink")}
          </Link>
        )}
      </div>
    </div>
  );
}
