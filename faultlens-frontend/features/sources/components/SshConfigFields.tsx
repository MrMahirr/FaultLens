"use client";

import { useId, useRef, type KeyboardEvent } from "react";
import { useTranslations } from "next-intl";
import { KeyRound, Lock, FileText, Container } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { Badge } from "@/shared/components/ui/Badge";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import type { SshAuthMethod, SshReadMode } from "../types/source.types";
import {
  SECRET_MASK,
  validateSshContainerId,
  validateSshFilePath,
  validateSshHost,
  validateSshPort,
  validateSshPrivateKey,
  validateSshUsername,
} from "../lib/sshValidation";

export interface SshConfigFieldsProps {
  host: string;
  setHost: (v: string) => void;
  port: string;
  setPort: (v: string) => void;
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
}

interface SegmentedOption<T extends string> {
  value: T;
  label: string;
  icon: React.ReactNode;
}

function SegmentedSwitch<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: SegmentedOption<T>[];
  onChange: (next: T) => void;
}) {
  const groupRef = useRef<HTMLDivElement>(null);

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const idx = options.findIndex((o) => o.value === value);
    let next = idx;
    if (e.key === "ArrowRight" || e.key === "ArrowDown") {
      next = (idx + 1) % options.length;
    } else if (e.key === "ArrowLeft" || e.key === "ArrowUp") {
      next = (idx - 1 + options.length) % options.length;
    } else if (e.key === "Home") {
      next = 0;
    } else if (e.key === "End") {
      next = options.length - 1;
    } else {
      return;
    }
    e.preventDefault();
    onChange(options[next].value);
    groupRef.current?.querySelectorAll<HTMLButtonElement>("[role=radio]")[next]?.focus();
  };

  return (
    <div className="field">
      <span className="label">{label}</span>
      <div
        ref={groupRef}
        role="radiogroup"
        aria-label={label}
        className="seg w-full"
        onKeyDown={onKeyDown}
      >
        {options.map((opt) => {
          const checked = opt.value === value;
          return (
            <button
              key={opt.value}
              type="button"
              role="radio"
              aria-checked={checked}
              tabIndex={checked ? 0 : -1}
              className="flex-1 inline-flex items-center justify-center gap-1.5"
              onClick={() => onChange(opt.value)}
            >
              <span aria-hidden="true" className="inline-flex">
                {opt.icon}
              </span>
              {opt.label}
            </button>
          );
        })}
      </div>
    </div>
  );
}

export function SshConfigFields({
  host,
  setHost,
  port,
  setPort,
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
}: SshConfigFieldsProps) {
  const t = useTranslations("sources.wizard");
  const tSsh = useTranslations("sources.wizard.ssh");
  const motionAllowed = useMotionAllowed();
  const keyAreaId = useId();
  const keyErrorId = `${keyAreaId}-error`;
  const keyHintId = `${keyAreaId}-hint`;

  const hostErr = host.trim() ? validateSshHost(host) : null;
  const portErr = port.trim() ? validateSshPort(port) : null;
  const usernameErr = username.trim() ? validateSshUsername(username) : null;
  const keyErr = privateKey.trim() ? validateSshPrivateKey(privateKey, hasStoredPrivateKey) : null;
  const filePathErr = logFilePath.trim() ? validateSshFilePath(logFilePath) : null;
  const containerErr = containerId.trim() ? validateSshContainerId(containerId) : null;

  const panelClass = motionAllowed ? "stack gap-3 swA" : "stack gap-3";
  const keepingStoredKey = hasStoredPrivateKey && !privateKey.trim();
  const keepingStoredPassphrase = hasStoredPassphrase && !passphrase;
  const keepingStoredPassword = hasStoredPassword && !password;

  return (
    <div className="stack gap-4">
      <div className="grid grid-cols-1 sm:grid-cols-[1fr_110px] gap-3">
        <Input
          label={tSsh("host")}
          placeholder="192.168.1.10"
          value={host}
          onChange={(e) => setHost(e.target.value)}
          error={hostErr ? tSsh(`errors.${hostErr}`) : undefined}
          className="mono"
          required
        />
        <Input
          label={tSsh("port")}
          placeholder="22"
          inputMode="numeric"
          value={port}
          onChange={(e) => setPort(e.target.value)}
          error={portErr ? tSsh(`errors.${portErr}`) : undefined}
          className="mono"
        />
      </div>

      <Input
        label={t("username")}
        placeholder="deploy"
        autoComplete="off"
        value={username}
        onChange={(e) => setUsername(e.target.value)}
        error={usernameErr ? tSsh(`errors.${usernameErr}`) : undefined}
        required
      />

      <SegmentedSwitch<SshAuthMethod>
        label={tSsh("authMethod")}
        value={authMethod}
        onChange={setAuthMethod}
        options={[
          { value: "privateKey", label: tSsh("authPrivateKey"), icon: <KeyRound size={14} /> },
          { value: "password", label: tSsh("authPassword"), icon: <Lock size={14} /> },
        ]}
      />

      {authMethod === "password" ? (
        <div key="auth-password" className={panelClass}>
          <Input
            label={t("password")}
            type="password"
            autoComplete="new-password"
            placeholder={
              keepingStoredPassword
                ? `${SECRET_MASK} (${tSsh("keepStoredPlaceholder")})`
                : undefined
            }
            hint={keepingStoredPassword ? tSsh("keepStoredPasswordHint") : t("passwordHint")}
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            required={!hasStoredPassword}
          />
        </div>
      ) : (
        <div key="auth-private-key" className={panelClass}>
          <div className="field w-full">
            <div className="between gap-2">
              <label htmlFor={keyAreaId} className="label">
                {tSsh("privateKey")}
              </label>
              {hasStoredPrivateKey && (
                <div className="row gap-1.5">
                  <Badge variant="outline">
                    {keepingStoredKey ? tSsh("storedKeyKept") : tSsh("replacingStoredKey")}
                  </Badge>
                  {!keepingStoredKey && (
                    <button type="button" className="link xs" onClick={() => setPrivateKey("")}>
                      {tSsh("keepStoredKeyAction")}
                    </button>
                  )}
                </div>
              )}
            </div>
            <textarea
              id={keyAreaId}
              rows={5}
              spellCheck={false}
              autoComplete="off"
              placeholder={
                keepingStoredKey
                  ? `${SECRET_MASK} — ${tSsh("keepStoredKeyPlaceholder")}`
                  : tSsh("privateKeyPlaceholder")
              }
              aria-invalid={keyErr ? true : undefined}
              aria-describedby={keyErr ? keyErrorId : keyHintId}
              className={`input mono ${keyErr ? "is-error" : ""}`}
              value={privateKey}
              onChange={(e) => setPrivateKey(e.target.value)}
              required={!hasStoredPrivateKey}
            />
            {keyErr ? (
              <p id={keyErrorId} className="err" role="alert">
                {tSsh(`errors.${keyErr}`)}
              </p>
            ) : (
              <p id={keyHintId} className="help">
                {keepingStoredKey ? tSsh("keepStoredKeyHint") : tSsh("privateKeyHint")}
              </p>
            )}
          </div>

          <Input
            label={tSsh("passphrase")}
            type="password"
            autoComplete="new-password"
            placeholder={
              keepingStoredPassphrase
                ? `${SECRET_MASK} (${tSsh("keepStoredPlaceholder")})`
                : tSsh("passphrasePlaceholder")
            }
            hint={
              keepingStoredPassphrase ? tSsh("keepStoredPassphraseHint") : tSsh("passphraseHint")
            }
            value={passphrase}
            onChange={(e) => setPassphrase(e.target.value)}
          />
        </div>
      )}

      <SegmentedSwitch<SshReadMode>
        label={tSsh("readMode")}
        value={readMode}
        onChange={setReadMode}
        options={[
          { value: "file", label: tSsh("modeFile"), icon: <FileText size={14} /> },
          { value: "docker", label: tSsh("modeDocker"), icon: <Container size={14} /> },
        ]}
      />

      {readMode === "file" ? (
        <div key="mode-file" className={panelClass}>
          <Input
            label={t("logFilePath")}
            placeholder="/var/log/nginx/*.log"
            hint={tSsh("filePathHint")}
            error={filePathErr ? tSsh(`errors.${filePathErr}`) : undefined}
            value={logFilePath}
            onChange={(e) => setLogFilePath(e.target.value)}
            className="mono"
            required
          />
        </div>
      ) : (
        <div key="mode-docker" className={panelClass}>
          <Input
            label={tSsh("containerId")}
            placeholder="f5d04ee310af"
            hint={tSsh("containerIdHint")}
            error={containerErr ? tSsh(`errors.${containerErr}`) : undefined}
            value={containerId}
            onChange={(e) => setContainerId(e.target.value)}
            className="mono"
            required
          />
        </div>
      )}
    </div>
  );
}
