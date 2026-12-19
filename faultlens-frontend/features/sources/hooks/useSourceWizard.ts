import { useState } from "react";
import toast from "react-hot-toast";
import { useTranslations } from "next-intl";
import { LogSourceType } from "@/shared/types/common.types";
import type {
  LogSourceDto,
  SshAuthMethod,
  SshReadMode,
} from "@/features/sources/types/source.types";
import {
  useTestConfigMutation,
  useTestConnectionMutation,
  useCreateSourceMutation,
  useUpdateSourceMutation,
} from "@/features/sources/api/useSourceMutation";
import {
  SECRET_MASK,
  parseSshHostAndPort,
  validateSshContainerId,
  validateSshFilePath,
  validateSshHost,
  validateSshPassword,
  validateSshPort,
  validateSshPrivateKey,
  validateSshUsername,
} from "@/features/sources/lib/sshValidation";
import { sourceErrorCode, sourceErrorMessage } from "@/features/sources/lib/sourceErrors";
import { useSourceErrorMessages } from "./useSourceErrorMessages";

export type TestOutcome = "success" | "needs_confirmation" | "mismatch" | "error" | null;

function parseRawConfig(raw?: string): Record<string, string> {
  if (!raw) return {};
  try {
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      const out: Record<string, string> = {};
      for (const [k, v] of Object.entries(parsed)) {
        if (v !== null && v !== undefined) out[k] = String(v);
      }
      return out;
    }
  } catch {
    // ignore malformed json
  }
  return {};
}

interface InitialValues {
  step: number;
  selectedType: LogSourceType | null;
  name: string;
  host: string;
  port: string;
  namespace: string;
  username: string;
  authMethod: SshAuthMethod;
  hasStoredPassword: boolean;
  hasStoredPrivateKey: boolean;
  hasStoredPassphrase: boolean;
  readMode: SshReadMode;
  logFilePath: string;
  containerId: string;
  expectedFingerprint: string | null;
}

function deriveInitialValues(editingSource?: LogSourceDto | null): InitialValues {
  const defaults: InitialValues = {
    step: 1,
    selectedType: null,
    name: "",
    host: "",
    port: "22",
    namespace: "",
    username: "",
    authMethod: "privateKey",
    hasStoredPassword: false,
    hasStoredPrivateKey: false,
    hasStoredPassphrase: false,
    readMode: "file",
    logFilePath: "",
    containerId: "",
    expectedFingerprint: null,
  };
  if (!editingSource) return defaults;

  const cfg = parseRawConfig(editingSource.config);
  const base: InitialValues = {
    ...defaults,
    step: 2,
    selectedType: editingSource.type,
    name: editingSource.name,
  };

  if (editingSource.type === LogSourceType.SSH) {
    const hp = parseSshHostAndPort(cfg.host, cfg.port);
    const hasStoredPrivateKey = cfg.privateKey === SECRET_MASK;
    const hasStoredPassphrase = cfg.passphrase === SECRET_MASK;
    const hasStoredPassword = cfg.password === SECRET_MASK;
    return {
      ...base,
      host: hp.host,
      port: hp.port,
      username: cfg.username ?? cfg.user ?? "",
      hasStoredPrivateKey,
      hasStoredPassphrase,
      hasStoredPassword,
      authMethod:
        hasStoredPrivateKey || (!hasStoredPassword && Boolean(cfg.privateKey))
          ? "privateKey"
          : "password",
      readMode: cfg.mode === "docker" ? "docker" : "file",
      logFilePath: cfg.logFilePath ?? cfg.path ?? "",
      containerId: cfg.containerId ?? "",
      expectedFingerprint: cfg.hostKeyFingerprint?.trim() || null,
    };
  }
  if (editingSource.type === LogSourceType.DOCKER) {
    return { ...base, host: cfg.dockerHost ?? "", logFilePath: cfg.containerId ?? "" };
  }
  if (editingSource.type === LogSourceType.KUBERNETES) {
    return { ...base, namespace: cfg.namespace ?? "" };
  }
  if (editingSource.type === LogSourceType.LOCAL_FILE) {
    return { ...base, logFilePath: cfg.logFilePath ?? "" };
  }
  return base;
}

export function useSourceWizard(onClose: () => void, editingSource?: LogSourceDto | null) {
  const t = useTranslations("sources.toast");
  const errorMessages = useSourceErrorMessages();
  const isEditing = Boolean(editingSource);
  const init = deriveInitialValues(editingSource);

  const [step, setStep] = useState(init.step);
  const [selectedType, setSelectedType] = useState<LogSourceType | null>(init.selectedType);
  const [name, setName] = useState(init.name);
  const [host, setHost] = useState(init.host);
  const [port, setPort] = useState(init.port);
  const [namespace, setNamespace] = useState(init.namespace);
  const [username, setUsername] = useState(init.username);
  const [authMethod, setAuthMethod] = useState<SshAuthMethod>(init.authMethod);
  const [password, setPassword] = useState("");
  const [privateKey, setPrivateKey] = useState("");
  const [passphrase, setPassphrase] = useState("");
  const [readMode, setReadMode] = useState<SshReadMode>(init.readMode);
  const [logFilePath, setLogFilePath] = useState(init.logFilePath);
  const [containerId, setContainerId] = useState(init.containerId);

  const [hasStoredPassword, setHasStoredPassword] = useState(init.hasStoredPassword);
  const [hasStoredPrivateKey, setHasStoredPrivateKey] = useState(init.hasStoredPrivateKey);
  const [hasStoredPassphrase, setHasStoredPassphrase] = useState(init.hasStoredPassphrase);

  // SSH host key TOFU state
  const [expectedFingerprint, setExpectedFingerprint] = useState<string | null>(
    init.expectedFingerprint,
  );
  const [observedFingerprint, setObservedFingerprint] = useState<string | null>(null);
  const [observedKeyType, setObservedKeyType] = useState<string | null>(null);
  const [fingerprintConfirmed, setFingerprintConfirmed] = useState(false);

  const [testResult, setTestResult] = useState<TestOutcome>(null);
  const [testErrorCode, setTestErrorCode] = useState<string | null>(null);
  const [testErrorMessage, setTestErrorMessage] = useState<string | null>(null);

  /** HTTP sources: the saved source, shown in the ingest setup step (4). */
  const [createdSource, setCreatedSource] = useState<LogSourceDto | null>(null);

  const testConfig = useTestConfigMutation();
  const testConnection = useTestConnectionMutation();
  const createSource = useCreateSourceMutation();
  const updateSource = useUpdateSourceMutation();

  const resetTestState = (clearExpected = false) => {
    setTestResult(null);
    setTestErrorCode(null);
    setTestErrorMessage(null);
    setObservedFingerprint(null);
    setObservedKeyType(null);
    setFingerprintConfirmed(false);
    if (clearExpected) {
      setExpectedFingerprint(null);
    }
  };

  const clearStoredSecrets = () => {
    setHasStoredPassword(false);
    setHasStoredPrivateKey(false);
    setHasStoredPassphrase(false);
  };

  const handleHostChange = (v: string) => {
    setHost(v);
    if (selectedType === LogSourceType.SSH) {
      clearStoredSecrets();
      resetTestState(true);
    }
  };

  const handlePortChange = (v: string) => {
    setPort(v);
    if (selectedType === LogSourceType.SSH) {
      clearStoredSecrets();
      resetTestState(true);
    }
  };

  const handleUsernameChange = (v: string) => {
    setUsername(v);
    if (selectedType === LogSourceType.SSH) {
      clearStoredSecrets();
      resetTestState(false);
    }
  };

  const handleTypeSelect = (type: LogSourceType) => {
    setSelectedType(type);
    resetTestState(true);
    setStep(2);
  };

  const isStep2Valid = (() => {
    if (!name.trim()) return false;
    if (selectedType !== LogSourceType.SSH) return true;
    if (validateSshHost(host)) return false;
    if (validateSshPort(port)) return false;
    if (validateSshUsername(username)) return false;
    if (authMethod === "password") {
      if (validateSshPassword(password, hasStoredPassword)) return false;
    } else {
      if (validateSshPrivateKey(privateKey, hasStoredPrivateKey)) return false;
    }
    if (readMode === "file") {
      if (validateSshFilePath(logFilePath)) return false;
    } else {
      if (validateSshContainerId(containerId)) return false;
    }
    return true;
  })();

  const buildConfigObj = (includeFingerprint?: string | null) => {
    let configObj: Record<string, string> = {};
    if (selectedType === LogSourceType.SSH) {
      configObj = {
        host: host.trim(),
        port: port.trim() || "22",
        username: username.trim(),
        mode: readMode,
      };
      if (readMode === "file") {
        configObj.logFilePath = logFilePath.trim();
      } else {
        configObj.containerId = containerId.trim();
      }
      if (authMethod === "privateKey") {
        const keyVal = privateKey.trim();
        if (keyVal) {
          configObj.privateKey = keyVal;
          if (passphrase) {
            configObj.passphrase = passphrase;
          }
        } else if (hasStoredPrivateKey) {
          configObj.privateKey = SECRET_MASK;
          if (passphrase) {
            configObj.passphrase = passphrase;
          } else if (hasStoredPassphrase) {
            configObj.passphrase = SECRET_MASK;
          }
        }
      } else {
        if (password) {
          configObj.password = password;
        } else if (hasStoredPassword) {
          configObj.password = SECRET_MASK;
        }
      }
      if (includeFingerprint) {
        configObj.hostKeyFingerprint = includeFingerprint;
      }
    } else if (selectedType === LogSourceType.DOCKER) {
      configObj = { dockerHost: host, containerId: logFilePath };
    } else if (selectedType === LogSourceType.KUBERNETES) {
      configObj = { namespace };
    } else if (selectedType === LogSourceType.LOCAL_FILE) {
      configObj = { logFilePath };
    }
    return configObj;
  };

  const handleTest = async () => {
    setTestErrorCode(null);
    setTestErrorMessage(null);

    const fingerprintToSend =
      selectedType === LogSourceType.SSH
        ? fingerprintConfirmed && observedFingerprint
          ? observedFingerprint
          : expectedFingerprint
        : null;

    const payload: Partial<LogSourceDto> = {
      name: name.trim(),
      type: selectedType!,
      config: JSON.stringify(buildConfigObj(fingerprintToSend)),
      enabled: editingSource ? editingSource.enabled : true,
    };

    try {
      const response = editingSource
        ? await testConnection.mutateAsync({ id: editingSource.id, override: payload })
        : await testConfig.mutateAsync(payload);

      if (response.hostKeyFingerprint) {
        setObservedFingerprint(response.hostKeyFingerprint);
        setObservedKeyType(response.hostKeyType ?? null);
      }

      if (response.connected) {
        setTestResult("success");
        setTestErrorCode(null);
        setTestErrorMessage(null);
        if (
          selectedType === LogSourceType.SSH &&
          response.hostKeyFingerprint &&
          expectedFingerprint &&
          response.hostKeyFingerprint === expectedFingerprint
        ) {
          setFingerprintConfirmed(true);
        }
        return;
      }

      setTestErrorCode(response.errorCode ?? null);
      setTestErrorMessage(response.errorMessage ?? null);

      if (response.errorCode === "HOST_KEY_UNVERIFIED") {
        setFingerprintConfirmed(false);
        setTestResult("needs_confirmation");
      } else if (response.errorCode === "HOST_KEY_MISMATCH") {
        setFingerprintConfirmed(false);
        setTestResult("mismatch");
      } else {
        setTestResult("error");
      }
    } catch (err) {
      setTestResult("error");
      setTestErrorCode(sourceErrorCode(err) ?? null);
      setTestErrorMessage(err instanceof Error ? err.message : null);
    }
  };

  const canSave =
    selectedType === LogSourceType.SSH
      ? testResult === "success" && fingerprintConfirmed && Boolean(observedFingerprint)
      : testResult === "success";

  const handleSave = async () => {
    const fingerprint = selectedType === LogSourceType.SSH ? observedFingerprint : null;
    const payload: Partial<LogSourceDto> = {
      name: name.trim(),
      type: selectedType!,
      config: JSON.stringify(buildConfigObj(fingerprint)),
      enabled: editingSource ? editingSource.enabled : true,
    };

    try {
      if (editingSource) {
        await updateSource.mutateAsync({ id: editingSource.id, data: payload });
        toast.success(t("updated"));
        onClose();
        return;
      }

      const saved = await createSource.mutateAsync(payload);
      if (selectedType === LogSourceType.HTTP) {
        // Pushed sources need a key and client setup next; the wizard continues there.
        setCreatedSource(saved);
        setStep(4);
        return;
      }
      toast.success(t("saved"));
      onClose();
    } catch (error) {
      // e.g. SOURCE_TYPE_NOT_ALLOWED, LOCAL_FILE_PATH_NOT_ALLOWED or SSH validation errors
      toast.error(sourceErrorMessage(error, errorMessages, t("saveFailed")));
    }
  };

  const handleClose = () => {
    onClose();
  };

  return {
    // State
    isEditing,
    step,
    setStep,
    selectedType,
    name,
    setName,
    host,
    setHost: handleHostChange,
    port,
    setPort: handlePortChange,
    namespace,
    setNamespace,
    username,
    setUsername: handleUsernameChange,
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
    expectedFingerprint,
    observedFingerprint,
    observedKeyType,
    fingerprintConfirmed,
    setFingerprintConfirmed,
    testResult,
    setTestResult,
    testErrorCode,
    testErrorMessage,
    createdSource,
    isStep2Valid,
    canSave,

    // Mutations state
    isTesting: testConfig.isPending || testConnection.isPending,
    isSaving: createSource.isPending || updateSource.isPending,

    // Actions
    handleTypeSelect,
    handleTest,
    handleSave,
    handleClose,
    resetTestState,
  };
}
