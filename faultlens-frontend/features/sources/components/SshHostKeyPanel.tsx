"use client";

import { useId } from "react";
import { useTranslations } from "next-intl";
import { AlertTriangle, ShieldCheck } from "lucide-react";
import { Badge } from "@/shared/components/ui/Badge";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";

export interface SshHostKeyPanelProps {
  /** Fingerprint presented by the SSH server during the test. */
  observedFingerprint: string;
  /** Key algorithm presented by the SSH server (e.g. ssh-ed25519). */
  observedKeyType: string | null;
  /** Previously stored fingerprint when editing or mismatched. */
  expectedFingerprint: string | null;
  /** True when the server's key differed from the stored fingerprint. */
  isMismatch: boolean;
  /** True when the server host key has been verified and auth succeeded. */
  isVerified: boolean;
  /** User confirmation checkbox state. */
  confirmed: boolean;
  onConfirmChange: (checked: boolean) => void;
}

export function hostKeyVerifyCommand(observedKeyType: string | null): string {
  const lower = (observedKeyType ?? "").toLowerCase();
  if (lower.includes("ecdsa")) {
    return "ssh-keygen -lf /etc/ssh/ssh_host_ecdsa_key.pub";
  }
  if (lower.includes("rsa")) {
    return "ssh-keygen -lf /etc/ssh/ssh_host_rsa_key.pub";
  }
  return "ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub";
}

export function SshHostKeyPanel({
  observedFingerprint,
  observedKeyType,
  expectedFingerprint,
  isMismatch,
  isVerified,
  confirmed,
  onConfirmChange,
}: SshHostKeyPanelProps) {
  const t = useTranslations("sources.wizard.ssh");
  const motionAllowed = useMotionAllowed();
  const checkboxId = useId();

  return (
    <section
      aria-label={t("hostKeyTitle")}
      className={`well p-3.5 stack gap-3 w-full ${motionAllowed ? "swA" : ""}`}
      style={
        isMismatch
          ? { borderColor: "var(--crit)", boxShadow: "inset 2px 0 0 var(--crit)" }
          : isVerified
            ? { borderColor: "var(--ok)", boxShadow: "inset 2px 0 0 var(--ok)" }
            : { borderColor: "var(--warn)", boxShadow: "inset 2px 0 0 var(--warn)" }
      }
      data-testid="ssh-host-key-panel"
    >
      <div className="between gap-2">
        <div className="row gap-2">
          {isMismatch ? (
            <AlertTriangle size={16} className="text-error shrink-0" aria-hidden="true" />
          ) : (
            <ShieldCheck
              size={16}
              className={isVerified ? "text-success shrink-0" : "shrink-0"}
              aria-hidden="true"
            />
          )}
          <h4 className="small font-medium m-0">
            {isMismatch ? t("hostKeyMismatchTitle") : t("hostKeyTitle")}
          </h4>
        </div>
        {observedKeyType && <Badge variant="outline">{observedKeyType}</Badge>}
      </div>

      {isMismatch && (
        <div className="stack gap-1.5" role="alert" data-testid="ssh-host-key-mismatch">
          <p className="xs text-error m-0">{t("hostKeyMismatchWarning")}</p>
          {expectedFingerprint && (
            <div className="xs t3">
              <span>{t("expectedFingerprint")}: </span>
              <code className="mono break-all">{expectedFingerprint}</code>
            </div>
          )}
        </div>
      )}

      <div className="stack gap-1">
        <span className="xs t3">{t("serverFingerprint")}</span>
        <code className="code mono xs break-all block p-2" data-testid="ssh-server-fingerprint">
          {observedFingerprint}
        </code>
      </div>

      <div className="stack gap-1">
        <p className="xs t3 m-0">{t("verifyCommandHint")}</p>
        <code className="mono xs t2 break-all" data-testid="ssh-keygen-command">
          {hostKeyVerifyCommand(observedKeyType)}
        </code>
      </div>

      <label
        htmlFor={checkboxId}
        className="flex items-start gap-2.5 cursor-pointer select-none pt-1"
      >
        <input
          id={checkboxId}
          type="checkbox"
          className="check mt-0.5"
          checked={confirmed}
          onChange={(e) => onConfirmChange(e.target.checked)}
        />
        <span className="small">
          {isMismatch ? t("confirmNewFingerprint") : t("confirmFingerprint")}
        </span>
      </label>
    </section>
  );
}
