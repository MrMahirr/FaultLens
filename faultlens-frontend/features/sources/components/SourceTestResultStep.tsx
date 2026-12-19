"use client";

import { useTranslations } from "next-intl";
import { CheckCircle2, XCircle, ArrowLeft } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { LogSourceType } from "@/shared/types/common.types";
import type { TestOutcome } from "../hooks/useSourceWizard";
import { SshHostKeyPanel } from "./SshHostKeyPanel";

interface SourceTestResultStepProps {
  name: string;
  selectedType: LogSourceType | null;
  testResult: TestOutcome;
  testErrorCode: string | null;
  testErrorMessage: string | null;
  expectedFingerprint: string | null;
  observedFingerprint: string | null;
  observedKeyType: string | null;
  fingerprintConfirmed: boolean;
  setFingerprintConfirmed: (checked: boolean) => void;
  canSave: boolean;
  isTesting: boolean;
  isSaving: boolean;
  onTest: () => void;
  onBack: () => void;
  onSave: () => void;
}

export function SourceTestResultStep({
  name,
  selectedType,
  testResult,
  testErrorCode,
  testErrorMessage,
  expectedFingerprint,
  observedFingerprint,
  observedKeyType,
  fingerprintConfirmed,
  setFingerprintConfirmed,
  canSave,
  isTesting,
  isSaving,
  onTest,
  onBack,
  onSave,
}: SourceTestResultStepProps) {
  const t = useTranslations("sources.wizard");
  const tSsh = useTranslations("sources.wizard.ssh");
  const tSources = useTranslations("sources");
  const tErrors = useTranslations("sources.errors");

  const isSsh = selectedType === LogSourceType.SSH;
  const showHostKeyPanel = isSsh && Boolean(observedFingerprint);
  const needsAuthTestAfterConfirm =
    isSsh &&
    (testResult === "needs_confirmation" || testResult === "mismatch") &&
    fingerprintConfirmed;

  const translatedError = (() => {
    if (testErrorCode === "SSH_AUTH_FAILED") return tSsh("errors.authFailed");
    if (testErrorCode === "SSH_INVALID_KEY") return tSsh("errors.invalidKey");
    if (testErrorCode === "SSH_CONNECTION_FAILED") return tSsh("errors.connectionFailed");
    if (testErrorCode === "SOURCE_TYPE_NOT_ALLOWED") return tErrors("SOURCE_TYPE_NOT_ALLOWED");
    if (testErrorCode === "SSH_TARGET_NOT_ALLOWED") return tErrors("SSH_TARGET_NOT_ALLOWED");
    return testErrorMessage || t("testFailed");
  })();

  const saveDisabledHint = (() => {
    if (canSave) return undefined;
    if (isSsh && observedFingerprint && !fingerprintConfirmed) {
      return tSsh("confirmBeforeSaveHint");
    }
    if (needsAuthTestAfterConfirm) {
      return tSsh("testAuthAfterConfirmHint");
    }
    return t("saveHint");
  })();

  return (
    <div className="stack gap-4 swA">
      <dl className="kv well p-3">
        <dt>{t("source")}</dt>
        <dd className="mono">{name}</dd>
        {selectedType && (
          <>
            <dt>{t("chooseType")}</dt>
            <dd>{tSources(`types.${selectedType}`)}</dd>
          </>
        )}
      </dl>

      {showHostKeyPanel && observedFingerprint && (
        <SshHostKeyPanel
          observedFingerprint={observedFingerprint}
          observedKeyType={observedKeyType}
          expectedFingerprint={expectedFingerprint}
          isMismatch={testResult === "mismatch"}
          isVerified={testResult === "success"}
          confirmed={fingerprintConfirmed}
          onConfirmChange={setFingerprintConfirmed}
        />
      )}

      <div className="flex flex-col items-center gap-3 py-3" aria-live="polite">
        {testResult === null && !isTesting && (
          <Button variant="secondary" onClick={onTest}>
            {t("test")}
          </Button>
        )}

        {isTesting && (
          <p className="row small t2" role="status">
            <span className="spinner" aria-hidden="true" />
            {t("testing")}
          </p>
        )}

        {!isTesting && testResult === "success" && (
          <p className="row small text-success font-medium">
            <CheckCircle2 size={18} aria-hidden="true" />
            {t("testOk")}
          </p>
        )}

        {!isTesting && (testResult === "needs_confirmation" || testResult === "mismatch") && (
          <div className="stack items-center gap-2 text-center">
            <p className="xs t3 m-0">
              {fingerprintConfirmed
                ? tSsh("testAuthAfterConfirmHint")
                : tSsh("confirmBeforeAuthHint")}
            </p>
            <Button
              variant={fingerprintConfirmed ? "secondary" : "ghost"}
              size="sm"
              onClick={onTest}
              disabled={!fingerprintConfirmed}
            >
              {tSsh("verifyAndTestAuth")}
            </Button>
          </div>
        )}

        {!isTesting && testResult === "error" && (
          <div className="stack items-center gap-2 text-center">
            <p className="row small text-error font-medium" role="alert">
              <XCircle size={18} aria-hidden="true" />
              {translatedError}
            </p>
            <Button variant="ghost" size="sm" onClick={onTest}>
              {t("test")}
            </Button>
          </div>
        )}
      </div>

      <div className="flex gap-2">
        <Button
          variant="secondary"
          icon={<ArrowLeft size={14} aria-hidden="true" />}
          onClick={onBack}
        >
          {t("back")}
        </Button>
        <Button
          variant="primary"
          fullWidth
          onClick={onSave}
          loading={isSaving}
          disabled={!canSave}
          title={saveDisabledHint}
        >
          {t("save")}
        </Button>
      </div>
    </div>
  );
}
