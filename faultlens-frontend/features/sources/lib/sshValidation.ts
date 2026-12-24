/**
 * Client-side validation helpers mirroring backend `SshSourceConfig`.
 */

/** Secret placeholder returned by the backend (SourceConfigSecrets.MASK). */
export const SECRET_MASK = "••••••••";

/** Absolute path using only [A-Za-z0-9._/*-], no "..", no trailing "/". */
export const SSH_FILE_PATH_PATTERN = /^\/[A-Za-z0-9._/*-]{1,1023}$/;

/** Valid Docker container ID or name (never starts with a dash). */
export const SSH_CONTAINER_ID_PATTERN = /^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$/;

/** Safe SSH host (IPv4, IPv6, hostname). */
export const SSH_HOST_PATTERN = /^[A-Za-z0-9._:[\]-]{1,255}$/;

/** Safe SSH username. */
export const SSH_USERNAME_PATTERN = /^[A-Za-z0-9._@+-]{1,128}$/;

export type SshValidationError =
  | "required"
  | "invalidHost"
  | "invalidPort"
  | "invalidUsername"
  | "invalidPrivateKey"
  | "invalidFilePath"
  | "invalidContainerId";

export function validateSshHost(raw: string): SshValidationError | null {
  const value = raw.trim();
  if (!value) return "required";
  if (!SSH_HOST_PATTERN.test(value)) return "invalidHost";
  return null;
}

export function validateSshPort(raw: string): SshValidationError | null {
  const value = raw.trim();
  if (!value) return null; // defaults to 22
  if (!/^\d+$/.test(value)) return "invalidPort";
  const num = Number(value);
  if (!Number.isInteger(num) || num < 1 || num > 65535) return "invalidPort";
  return null;
}

export function validateSshUsername(raw: string): SshValidationError | null {
  const value = raw.trim();
  if (!value) return "required";
  if (!SSH_USERNAME_PATTERN.test(value)) return "invalidUsername";
  return null;
}

export function validateSshPrivateKey(
  raw: string,
  hasStoredKey: boolean,
): SshValidationError | null {
  const value = raw.trim();
  if (!value) {
    return hasStoredKey ? null : "required";
  }
  if (hasStoredKey && value === SECRET_MASK) {
    return null;
  }
  if (!value.includes("-----BEGIN ") || !value.includes("-----END ")) {
    return "invalidPrivateKey";
  }
  return null;
}

export function validateSshPassword(
  raw: string,
  hasStoredPassword: boolean,
): SshValidationError | null {
  if (!raw) {
    return hasStoredPassword ? null : "required";
  }
  return null;
}

export function validateSshFilePath(raw: string): SshValidationError | null {
  const value = raw.trim();
  if (!value) return "required";
  if (!SSH_FILE_PATH_PATTERN.test(value) || value.includes("..") || value.endsWith("/")) {
    return "invalidFilePath";
  }
  return null;
}

export function validateSshContainerId(raw: string): SshValidationError | null {
  const value = raw.trim();
  if (!value) return "required";
  if (!SSH_CONTAINER_ID_PATTERN.test(value)) return "invalidContainerId";
  return null;
}

/** Splits legacy "host:port" or "[ipv6]:port" and strips brackets from IPv6 literals. */
export function parseSshHostAndPort(
  rawHost?: string,
  rawPort?: string,
): { host: string; port: string } {
  let host = (rawHost ?? "").trim();
  let port = (rawPort ?? "").trim();
  if (host.startsWith("[")) {
    const close = host.indexOf("]");
    if (close > 1) {
      const inner = host.slice(1, close);
      if (close === host.length - 1) {
        host = inner;
      } else if (host[close + 1] === ":") {
        if (!port) {
          port = host.slice(close + 2);
        }
        host = inner;
      }
    }
  } else if (!port) {
    const first = host.indexOf(":");
    const last = host.lastIndexOf(":");
    if (first > 0 && first === last) {
      port = host.slice(first + 1);
      host = host.slice(0, first);
    }
  }
  return { host, port: port || "22" };
}
