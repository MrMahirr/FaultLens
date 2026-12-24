import { describe, expect, it } from "vitest";
import {
  SECRET_MASK,
  parseSshHostAndPort,
  validateSshContainerId,
  validateSshFilePath,
  validateSshHost,
  validateSshPort,
  validateSshPrivateKey,
} from "./sshValidation";

describe("sshValidation", () => {
  it("accepts safe absolute log paths including globs", () => {
    expect(validateSshFilePath("/var/log/syslog")).toBeNull();
    expect(validateSshFilePath("/var/log/nginx/*.log")).toBeNull();
    expect(validateSshFilePath("/opt/my-app_1/logs/api-2026.log")).toBeNull();
  });

  it("rejects shell injection and traversal attempts in logFilePath", () => {
    for (const bad of [
      "var/log/syslog",
      "/var/log/app.log; rm -rf /",
      "/var/log/$(whoami).log",
      "/var/log/`id`.log",
      "/var/log/my app.log",
      "/var/log/../etc/passwd",
      "/var/log/",
      "/var/log/app.log | cat",
      "/var/log/app.log && id",
      "/var/log/'app'.log",
    ]) {
      expect(validateSshFilePath(bad), bad).toBe("invalidFilePath");
    }
  });

  it("accepts valid Docker container IDs and names and rejects injection", () => {
    expect(validateSshContainerId("f5d04ee310af")).toBeNull();
    expect(validateSshContainerId("orders-api_1.prod")).toBeNull();

    for (const bad of [
      "-leading-dash",
      "api; rm -rf /",
      "api$(id)",
      "api`id`",
      "api name",
      "../etc",
      "a".repeat(129),
    ]) {
      expect(validateSshContainerId(bad), bad).toBe("invalidContainerId");
    }
  });

  it("validates PEM/OpenSSH private key content and supports masked stored keys", () => {
    const pem = "-----BEGIN OPENSSH PRIVATE KEY-----\nabc\n-----END OPENSSH PRIVATE KEY-----";
    expect(validateSshPrivateKey(pem, false)).toBeNull();
    expect(validateSshPrivateKey("/root/.ssh/id_ed25519", false)).toBe("invalidPrivateKey");
    expect(validateSshPrivateKey("", false)).toBe("required");
    expect(validateSshPrivateKey("", true)).toBeNull();
    expect(validateSshPrivateKey(SECRET_MASK, true)).toBeNull();
  });

  it("validates host and port and parses legacy host:port", () => {
    expect(validateSshHost("10.0.0.5")).toBeNull();
    expect(validateSshHost("bad host; id")).toBe("invalidHost");
    expect(validateSshPort("22")).toBeNull();
    expect(validateSshPort("0")).toBe("invalidPort");
    expect(validateSshPort("70000")).toBe("invalidPort");
    expect(parseSshHostAndPort("10.0.0.5:2222")).toEqual({ host: "10.0.0.5", port: "2222" });
    expect(parseSshHostAndPort("10.0.0.5", "2200")).toEqual({ host: "10.0.0.5", port: "2200" });
    expect(parseSshHostAndPort("[::1]")).toEqual({ host: "::1", port: "22" });
    expect(parseSshHostAndPort("[::1]", "2222")).toEqual({ host: "::1", port: "2222" });
    expect(parseSshHostAndPort("[::1]:2222")).toEqual({ host: "::1", port: "2222" });
  });
});
