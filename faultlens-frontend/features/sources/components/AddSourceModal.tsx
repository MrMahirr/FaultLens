"use client";

import { useTranslations } from "next-intl";
import { HelpButton } from "@/features/help/components/HelpButton";
import { Modal } from "@/shared/components/ui/Modal";
import { useSourceWizard } from "../hooks/useSourceWizard";
import { SourceTypeSelectionStep } from "./SourceTypeSelectionStep";
import { SourceConfigFormStep } from "./SourceConfigFormStep";
import { SourceTestResultStep } from "./SourceTestResultStep";
import { IngestSetup } from "./IngestSetup";
import { Button } from "@/shared/components/ui/Button";
import { LogSourceType } from "@/shared/types/common.types";
import { useHostSourcePolicy } from "../hooks/useHostSourcePolicy";
import { hostSourcesAllowed } from "../lib/hostSources";
import { sourceWizardHelpTopic } from "../lib/sourceHelpTopic";
import type { LogSourceDto } from "../types/source.types";

interface AddSourceModalProps {
  isOpen: boolean;
  onClose: () => void;
  /** When set, opens the wizard in edit mode prefilled with this source. */
  editingSource?: LogSourceDto | null;
}

function AddSourceModalContent({
  onClose,
  editingSource,
}: {
  onClose: () => void;
  editingSource?: LogSourceDto | null;
}) {
  const t = useTranslations("sources.wizard");
  const tIngest = useTranslations("sources.ingest");
  const wizard = useSourceWizard(onClose, editingSource);
  const hostAllowed = hostSourcesAllowed(useHostSourcePolicy());

  const steps = wizard.isEditing
    ? [2, 3]
    : wizard.selectedType === LogSourceType.HTTP
      ? [1, 2, 3, 4]
      : [1, 2, 3];

  const displayStep = wizard.isEditing ? wizard.step - 1 : wizard.step;
  const helpTopic = sourceWizardHelpTopic(wizard.step, wizard.selectedType);

  return (
    <Modal
      isOpen
      onClose={wizard.handleClose}
      title={wizard.isEditing ? t("editTitle") : t("title")}
      help={<HelpButton topic={helpTopic} />}
      description={`${t("step", { step: displayStep })} · ${t(`steps.${wizard.step as 1 | 2 | 3 | 4}`)}`}
      size="lg"
    >
      {/* Progress (Instrument .steps) */}
      <div className="steps" aria-hidden="true">
        {steps.map((n) => (
          <i key={n} style={{ ["--k" as string]: wizard.step >= n ? 1 : 0 }} />
        ))}
      </div>

      {wizard.step === 1 && !wizard.isEditing && (
        <SourceTypeSelectionStep
          selectedType={wizard.selectedType}
          onSelect={wizard.handleTypeSelect}
          hostSourcesAllowed={hostAllowed}
        />
      )}

      {wizard.step === 2 && (
        <SourceConfigFormStep
          isEditing={wizard.isEditing}
          selectedType={wizard.selectedType}
          name={wizard.name}
          setName={wizard.setName}
          host={wizard.host}
          setHost={wizard.setHost}
          port={wizard.port}
          setPort={wizard.setPort}
          namespace={wizard.namespace}
          setNamespace={wizard.setNamespace}
          username={wizard.username}
          setUsername={wizard.setUsername}
          authMethod={wizard.authMethod}
          setAuthMethod={wizard.setAuthMethod}
          password={wizard.password}
          setPassword={wizard.setPassword}
          privateKey={wizard.privateKey}
          setPrivateKey={wizard.setPrivateKey}
          passphrase={wizard.passphrase}
          setPassphrase={wizard.setPassphrase}
          hasStoredPassword={wizard.hasStoredPassword}
          hasStoredPrivateKey={wizard.hasStoredPrivateKey}
          hasStoredPassphrase={wizard.hasStoredPassphrase}
          readMode={wizard.readMode}
          setReadMode={wizard.setReadMode}
          logFilePath={wizard.logFilePath}
          setLogFilePath={wizard.setLogFilePath}
          containerId={wizard.containerId}
          setContainerId={wizard.setContainerId}
          isValid={wizard.isStep2Valid}
          onBack={() => wizard.setStep(1)}
          onNext={() => {
            wizard.setTestResult(null);
            wizard.setStep(3);
          }}
        />
      )}

      {wizard.step === 3 && (
        <SourceTestResultStep
          name={wizard.name}
          selectedType={wizard.selectedType}
          testResult={wizard.testResult}
          testErrorCode={wizard.testErrorCode}
          testErrorMessage={wizard.testErrorMessage}
          expectedFingerprint={wizard.expectedFingerprint}
          observedFingerprint={wizard.observedFingerprint}
          observedKeyType={wizard.observedKeyType}
          fingerprintConfirmed={wizard.fingerprintConfirmed}
          setFingerprintConfirmed={wizard.setFingerprintConfirmed}
          canSave={wizard.canSave}
          isTesting={wizard.isTesting}
          isSaving={wizard.isSaving}
          onTest={wizard.handleTest}
          onBack={() => {
            wizard.setStep(2);
            wizard.setTestResult(null);
          }}
          onSave={wizard.handleSave}
        />
      )}

      {wizard.step === 4 && wizard.createdSource && (
        <>
          <IngestSetup sourceId={wizard.createdSource.id} sourceName={wizard.createdSource.name} />
          <div className="flex justify-end">
            <Button variant="primary" onClick={wizard.handleClose}>
              {tIngest("done")}
            </Button>
          </div>
        </>
      )}
    </Modal>
  );
}

export function AddSourceModal({ isOpen, onClose, editingSource }: AddSourceModalProps) {
  if (!isOpen) return null;
  const key = editingSource ? `edit-${editingSource.id}-${editingSource.config}` : "create";
  return <AddSourceModalContent key={key} onClose={onClose} editingSource={editingSource} />;
}
