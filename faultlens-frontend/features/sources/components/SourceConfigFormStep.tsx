"use client";

import { useTranslations } from "next-intl";
import { ArrowLeft, ArrowRight } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { Button } from "@/shared/components/ui/Button";
import { LogSourceType } from "@/shared/types/common.types";
import type { SshAuthMethod, SshReadMode } from "../types/source.types";
import { SshConfigFields } from "./SshConfigFields";

interface SourceConfigFormStepProps {
  isEditing?: boolean;
  selectedType: LogSourceType | null;
  name: string;
  setName: (v: string) => void;
  host: string;
  setHost: (v: string) => void;
  port: string;
  setPort: (v: string) => void;
  namespace: string;
  setNamespace: (v: string) => void;
  username: string;
  setUsername: (v: string) => void;
  authMethod: SshAuthMethod;
  setAuthMethod: (v: SshAuthMethod) => void;
  password: string;
  setPassword: (v: string) => void;
  privateKey: string;
  setPrivateKey: (v: string) => void;
  passphrase: string;
  setPassphrase: (v: string) => void;
  hasStoredPassword: boolean;
  hasStoredPrivateKey: boolean;
  hasStoredPassphrase: boolean;
  readMode: SshReadMode;
  setReadMode: (v: SshReadMode) => void;
  logFilePath: string;
  setLogFilePath: (v: string) => void;
  containerId: string;
  setContainerId: (v: string) => void;
  isValid: boolean;
  onBack: () => void;
  onNext: () => void;
}

export function SourceConfigFormStep({
  isEditing = false,
  selectedType,
  name,
  setName,
  host,
  setHost,
  port,
  setPort,
  namespace,
  setNamespace,
  username,
  setUsername,
  authMethod,
  setAuthMethod,
  password,
  setPassword,
  privateKey,
  setPrivateKey,
  passphrase,
  setPassphrase,
  hasStoredPassword,
  hasStoredPrivateKey,
  hasStoredPassphrase,
  readMode,
  setReadMode,
  logFilePath,
  setLogFilePath,
  containerId,
  setContainerId,
  isValid,
  onBack,
  onNext,
}: SourceConfigFormStepProps) {
  const t = useTranslations("sources.wizard");

  return (
    <form
      className="stack gap-4 swA"
      onSubmit={(e) => {
        e.preventDefault();
        if (isValid) onNext();
      }}
    >
      <Input
        label={t("name")}
        placeholder={t("namePlaceholder")}
        value={name}
        onChange={(e) => setName(e.target.value)}
        required
        autoFocus
      />

      {selectedType === LogSourceType.KUBERNETES && (
        <Input
          label={t("namespace")}
          placeholder="default"
          value={namespace}
          onChange={(e) => setNamespace(e.target.value)}
          className="mono"
        />
      )}

      {selectedType === LogSourceType.SSH && (
        <SshConfigFields
          host={host}
          setHost={setHost}
          port={port}
          setPort={setPort}
          username={username}
          setUsername={setUsername}
          authMethod={authMethod}
          setAuthMethod={setAuthMethod}
          password={password}
          setPassword={setPassword}
          privateKey={privateKey}
          setPrivateKey={setPrivateKey}
          passphrase={passphrase}
          setPassphrase={setPassphrase}
          hasStoredPassword={hasStoredPassword}
          hasStoredPrivateKey={hasStoredPrivateKey}
          hasStoredPassphrase={hasStoredPassphrase}
          readMode={readMode}
          setReadMode={setReadMode}
          logFilePath={logFilePath}
          setLogFilePath={setLogFilePath}
          containerId={containerId}
          setContainerId={setContainerId}
        />
      )}

      {selectedType === LogSourceType.DOCKER && (
        <>
          <Input
            label={t("container")}
            placeholder="faultlens-frontend"
            value={logFilePath}
            onChange={(e) => setLogFilePath(e.target.value)}
            className="mono"
          />
          <Input
            label={t("dockerHost")}
            placeholder={t("dockerHostPlaceholder")}
            value={host}
            onChange={(e) => setHost(e.target.value)}
            className="mono"
          />
        </>
      )}

      {selectedType === LogSourceType.LOCAL_FILE && (
        <Input
          label={t("localPath")}
          placeholder={t("localPathPlaceholder")}
          value={logFilePath}
          onChange={(e) => setLogFilePath(e.target.value)}
          className="mono"
        />
      )}

      <div className="flex gap-2 pt-2">
        {!isEditing && (
          <Button
            variant="secondary"
            icon={<ArrowLeft size={14} aria-hidden="true" />}
            onClick={onBack}
          >
            {t("back")}
          </Button>
        )}
        <Button
          type="submit"
          variant="primary"
          icon={<ArrowRight size={14} aria-hidden="true" />}
          iconPosition="right"
          disabled={!isValid}
          fullWidth
        >
          {t("next")}
        </Button>
      </div>
    </form>
  );
}
