"use client";

import { useEffect, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, CheckCircle2, Link2, RefreshCw, Unlink } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { useConfirm } from "@/shared/components/ui/ConfirmDialog";
import { GoogleMark } from "@/features/auth/components/GoogleButton";
import { useAuthConfig } from "@/features/auth/api/useAuthConfig";
import {
  accountKeys,
  useAccountIdentitiesQuery,
  useUnlinkGoogleMutation,
} from "@/features/auth/api/useAccount";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { useOneShotQueryParam } from "@/shared/hooks/useOneShotQueryParam";
import { LinkGoogleModal } from "./LinkGoogleModal";

/**
 * Connected external identity providers card (currently Google).
 * - Lists linked identities from `GET /account/identities`.
 * - Offers "Connect Google" (password modal → `POST /account/identities/google`) when Google OAuth
 *   is enabled (`useAuthConfig`) and not yet linked.
 * - Offers "Disconnect" (confirm dialog → `DELETE /account/identities/google`), handling
 *   `409 PASSWORD_REQUIRED` by explaining the user must set a password first.
 * - Handles `/account?linked=google` return: shows success toast once and strips the query param.
 */
export function AccountIdentitiesCard() {
  const t = useTranslations("settings.account.identities");
  const tCommon = useTranslations("common");
  const queryClient = useQueryClient();
  const identitiesQuery = useAccountIdentitiesQuery();
  const authConfigQuery = useAuthConfig();
  const unlinkMutation = useUnlinkGoogleMutation();
  const { confirm, dialog } = useConfirm();

  const [linkModalOpen, setLinkModalOpen] = useState(false);
  const [unlinkPasswordRequired, setUnlinkPasswordRequired] = useState(false);
  const [statusMessage, setStatusMessage] = useState<string | null>(null);
  const linkedHandledRef = useRef(false);

  // Return from the Google link callback (`/account?linked=google`): announce once; the hook
  // removes the parameter (and pins the Account tab) from the address bar.
  const linked = useOneShotQueryParam("linked", { ensure: { tab: "account" } });
  useEffect(() => {
    if (linked !== "google" || linkedHandledRef.current) return;
    linkedHandledRef.current = true;
    toast.success(t("linkedToast"));
    void queryClient.invalidateQueries({ queryKey: accountKeys.all });
  }, [linked, queryClient, t]);

  const googleIdentity = identitiesQuery.data?.identities?.find(
    (item) => item.provider.toLowerCase() === "google",
  );
  const googleEnabled = authConfigQuery.data?.googleEnabled ?? false;

  const handleDisconnect = () => {
    setUnlinkPasswordRequired(false);
    setStatusMessage(null);
    confirm({
      title: t("unlinkTitle"),
      description: t("unlinkDescription"),
      confirmLabel: t("unlinkConfirm"),
      destructive: true,
      onConfirm: async () => {
        try {
          await unlinkMutation.mutateAsync();
          setStatusMessage(t("unlinkedToast"));
          toast.success(t("unlinkedToast"));
        } catch (err) {
          const code = getApiErrorCode(err);
          if (code === "PASSWORD_REQUIRED") {
            setUnlinkPasswordRequired(true);
            toast.error(t("unlinkPasswordRequired"));
            // Close confirm dialog so the user immediately sees the inline guidance & link.
            return;
          }
          toast.error(getApiErrorMessage(err, t("unlinkFailed")));
          throw err;
        }
      },
    });
  };

  return (
    <section className="card" aria-labelledby="account-identities-title">
      <div className="panel-h">
        <h3 id="account-identities-title" className="h3 row">
          <Link2 size={15} className="t3" aria-hidden="true" />
          {t("title")}
        </h3>
      </div>

      <div className="p-4 stack gap-4">
        <p className="xs t3">{t("subtitle")}</p>

        {identitiesQuery.isLoading ? (
          <div className="skel h-[56px]" aria-hidden="true" />
        ) : identitiesQuery.isError ? (
          <div className="banner c-crit" role="alert">
            <AlertTriangle size={14} aria-hidden="true" />
            <div className="flex-1 min-w-0 between gap-2">
              <p className="xs">{t("loadFailed")}</p>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                icon={<RefreshCw size={13} aria-hidden="true" />}
                onClick={() => void identitiesQuery.refetch()}
              >
                {tCommon("retry")}
              </Button>
            </div>
          </div>
        ) : (
          <div className="stack gap-3">
            <div className="well p-3 between gap-3">
              <div className="row gap-3 min-w-0">
                <span className="inline-flex items-center justify-center w-9 h-9 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] shrink-0">
                  <GoogleMark />
                </span>
                <div className="min-w-0">
                  <div className="row gap-2">
                    <span className="small font-medium">{t("google")}</span>
                    {googleIdentity ? (
                      <span className="badge c-ok inline-flex items-center gap-1">
                        <CheckCircle2 size={11} aria-hidden="true" />
                        {t("connected")}
                      </span>
                    ) : (
                      <span className="badge">{t("notConnected")}</span>
                    )}
                  </div>
                  {googleIdentity?.email && (
                    <p className="xs t3 mt-0.5 truncate">{googleIdentity.email}</p>
                  )}
                  {!googleIdentity && authConfigQuery.isSuccess && !googleEnabled && (
                    <p className="xs t3 mt-0.5">{t("googleDisabled")}</p>
                  )}
                </div>
              </div>

              <div className="shrink-0">
                {googleIdentity ? (
                  <Button
                    type="button"
                    variant="danger"
                    size="sm"
                    icon={<Unlink size={14} aria-hidden="true" />}
                    onClick={handleDisconnect}
                  >
                    {t("disconnect")}
                  </Button>
                ) : googleEnabled ? (
                  <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    icon={<Link2 size={14} aria-hidden="true" />}
                    onClick={() => setLinkModalOpen(true)}
                  >
                    {t("connectGoogle")}
                  </Button>
                ) : null}
              </div>
            </div>

            {unlinkPasswordRequired && (
              <div className="banner c-warn" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p className="xs t2">
                  {t("unlinkPasswordRequired")}{" "}
                  <a href="#account-password" className="link font-medium">
                    {t("unlinkPasswordRequiredLink")}
                  </a>
                </p>
              </div>
            )}
          </div>
        )}

        <span className="sr" role="status" aria-live="polite" aria-atomic="true">
          {statusMessage ?? ""}
        </span>
      </div>

      <LinkGoogleModal isOpen={linkModalOpen} onClose={() => setLinkModalOpen(false)} />
      {dialog}
    </section>
  );
}
