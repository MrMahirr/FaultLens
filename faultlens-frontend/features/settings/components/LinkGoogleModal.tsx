"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import { AlertTriangle } from "lucide-react";
import { Modal } from "@/shared/components/ui/Modal";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useStartGoogleLinkMutation } from "@/features/auth/api/useAccount";
import { getApiErrorCode, getApiErrorMessage, getApiRetryAfterSeconds } from "@/shared/api/errors";
import { navigateTo } from "@/shared/lib/navigation";

interface LinkGoogleModalProps {
  isOpen: boolean;
  onClose: () => void;
}

/**
 * Password re-authentication modal before starting the Google OAuth2 link flow.
 * Posts to `POST /account/identities/google` with `withCredentials: true` (so the browser stores
 * the `fl_oauth_link` HttpOnly cookie) and then performs a full-page navigation to `authorizeUrl`.
 * A 401 `INVALID_CREDENTIALS` answer is rendered as a password field error and never logs out.
 */
export function LinkGoogleModal({ isOpen, onClose }: LinkGoogleModalProps) {
  const t = useTranslations("settings.account.identities.linkModal");
  const tCommon = useTranslations("common");
  const linkMutation = useStartGoogleLinkMutation();

  const [password, setPassword] = useState("");
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [bannerError, setBannerError] = useState<string | null>(null);
  const [redirecting, setRedirecting] = useState(false);

  const busy = linkMutation.isPending || redirecting;

  const handleClose = () => {
    if (busy) return;
    setPassword("");
    setFieldError(null);
    setBannerError(null);
    onClose();
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!password || busy) return;
    setFieldError(null);
    setBannerError(null);
    try {
      const { authorizeUrl } = await linkMutation.mutateAsync({ password });
      setRedirecting(true);
      navigateTo(authorizeUrl);
    } catch (err) {
      const code = getApiErrorCode(err);
      const retryAfter = getApiRetryAfterSeconds(err);
      if (code === "INVALID_CREDENTIALS" || code === "INVALID_CURRENT_PASSWORD") {
        setFieldError(t("wrongPassword"));
      } else if (code === "LOGIN_LOCKED" || code === "RATE_LIMITED") {
        setBannerError(
          retryAfter !== undefined ? t("lockedRetryAfter", { seconds: retryAfter }) : t("locked"),
        );
      } else if (code === "IDENTITY_ALREADY_LINKED") {
        setBannerError(t("alreadyLinked"));
      } else if (code === "ACCOUNT_MANAGED") {
        setBannerError(t("managed"));
      } else if (code === "OAUTH_DISABLED") {
        setBannerError(t("disabled"));
      } else {
        setBannerError(getApiErrorMessage(err, t("failed")));
      }
    }
  };

  return (
    <Modal
      isOpen={isOpen}
      onClose={handleClose}
      title={t("title")}
      description={t("description")}
      size="sm"
      closeOnBackdrop={!busy}
      closeOnEsc={!busy}
      footer={
        <>
          <Button variant="secondary" onClick={handleClose} disabled={busy}>
            {tCommon("cancel")}
          </Button>
          <Button
            type="submit"
            form="link-google-form"
            variant="primary"
            loading={busy}
            disabled={!password}
          >
            {redirecting ? t("redirecting") : t("submit")}
          </Button>
        </>
      }
    >
      <form id="link-google-form" onSubmit={(e) => void handleSubmit(e)} className="stack gap-3">
        <PasswordInput
          label={t("passwordLabel")}
          autoComplete="current-password"
          autoFocus
          required
          value={password}
          error={fieldError ?? undefined}
          onChange={(e) => {
            setPassword(e.target.value);
            setFieldError(null);
          }}
        />

        {bannerError && (
          <div className="banner c-crit" role="alert">
            <AlertTriangle size={14} aria-hidden="true" />
            <p className="xs">{bannerError}</p>
          </div>
        )}
      </form>
    </Modal>
  );
}
