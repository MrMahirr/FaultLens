import { describe, expect, it } from "vitest";
import { LogSourceType } from "@/shared/types/common.types";
import {
  hostSourcesAllowed,
  isHostSourceBlocked,
  isHostSourceType,
  selectableSourceTypes,
  sourceErrorCodeIn,
} from "./hostSources";

const ALL = Object.values(LogSourceType);

describe("hostSourcesAllowed", () => {
  it("is true only for an explicit true", () => {
    expect(hostSourcesAllowed({ allowHostSources: true })).toBe(true);
    expect(hostSourcesAllowed({ allowHostSources: false })).toBe(false);
  });

  it("treats a missing flag and an unknown workspace as not permitted", () => {
    expect(hostSourcesAllowed({})).toBe(false);
    expect(hostSourcesAllowed({ allowHostSources: null })).toBe(false);
    expect(hostSourcesAllowed(null)).toBe(false);
    expect(hostSourcesAllowed(undefined)).toBe(false);
  });
});

describe("selectableSourceTypes", () => {
  it("offers every type where permitted", () => {
    expect(selectableSourceTypes(ALL, true)).toEqual(ALL);
  });

  it("hides exactly Docker, local file and Kubernetes where not permitted", () => {
    const offered = selectableSourceTypes(ALL, false);
    expect(offered).toContain(LogSourceType.SSH);
    expect(offered).toContain(LogSourceType.HTTP);
    expect(offered).not.toContain(LogSourceType.DOCKER);
    expect(offered).not.toContain(LogSourceType.LOCAL_FILE);
    expect(offered).not.toContain(LogSourceType.KUBERNETES);
    expect(ALL.filter((type) => !offered.includes(type)).every(isHostSourceType)).toBe(true);
  });
});

describe("sourceErrorCodeIn", () => {
  it("finds a known code inside the collector's text", () => {
    expect(sourceErrorCodeIn("SOURCE_TYPE_NOT_ALLOWED: docker")).toBe("SOURCE_TYPE_NOT_ALLOWED");
    expect(sourceErrorCodeIn("SSH_TARGET_NOT_ALLOWED")).toBe("SSH_TARGET_NOT_ALLOWED");
  });

  it("matches the code at the start of the text only", () => {
    expect(sourceErrorCodeIn("failed: SOURCE_TYPE_NOT_ALLOWED")).toBeUndefined();
  });

  it("does not treat SOURCE_CHANGED as a refused source", () => {
    expect(sourceErrorCodeIn("SOURCE_CHANGED: the source was changed")).toBeUndefined();
  });

  it("ignores other text", () => {
    expect(sourceErrorCodeIn("connection refused")).toBeUndefined();
    expect(sourceErrorCodeIn(null)).toBeUndefined();
  });
});

describe("isHostSourceBlocked", () => {
  const docker = { type: LogSourceType.DOCKER, lastError: null };

  it("blocks a host type in a workspace without the permission", () => {
    expect(isHostSourceBlocked(docker, { allowHostSources: false })).toBe(true);
    expect(isHostSourceBlocked(docker, {})).toBe(true);
  });

  it("does not block a permitted workspace or a type that is not a host type", () => {
    expect(isHostSourceBlocked(docker, { allowHostSources: true })).toBe(false);
    expect(
      isHostSourceBlocked(
        { type: LogSourceType.SSH, lastError: null },
        { allowHostSources: false },
      ),
    ).toBe(false);
  });

  it("waits for the workspace, but trusts the collector's refusal at once", () => {
    expect(isHostSourceBlocked(docker, null)).toBe(false);
    expect(isHostSourceBlocked({ ...docker, lastError: "SOURCE_TYPE_NOT_ALLOWED" }, null)).toBe(
      true,
    );
  });

  it("lets a known workspace outvote a stale last_error", () => {
    const stale = {
      ...docker,
      lastError: "SOURCE_TYPE_NOT_ALLOWED: this workspace may not use it",
    };
    expect(isHostSourceBlocked(stale, { allowHostSources: true })).toBe(false);
  });

  it("ignores the stale text on a source that is no longer a host type", () => {
    const ssh = { type: LogSourceType.SSH, lastError: "SOURCE_TYPE_NOT_ALLOWED: old" };
    expect(isHostSourceBlocked(ssh, null)).toBe(false);
    expect(isHostSourceBlocked(ssh, { allowHostSources: false })).toBe(false);
  });

  it("does not block an SSH source that only has a private target", () => {
    const ssh = { type: LogSourceType.SSH, lastError: "SSH_TARGET_NOT_ALLOWED" };
    expect(isHostSourceBlocked(ssh, { allowHostSources: false })).toBe(false);
  });
});
