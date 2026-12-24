import { describe, expect, it } from "vitest";
import { member } from "../testing/fixtures";
import { hasAnyAction, memberActions, ownersOf } from "./memberRules";

const owner = member({ userId: 1, username: "alice", role: "OWNER" });
const admin = member({ userId: 3, username: "chris", role: "ADMIN" });
const plain = member({ userId: 2, username: "bora", role: "MEMBER" });
const staff = member({ userId: 4, username: "staff", role: "MEMBER", managed: true });

describe("memberActions", () => {
  it("gives a plain member nothing", () => {
    for (const row of [owner, admin, plain, staff]) {
      expect(hasAnyAction(memberActions("MEMBER", 2, row, 1))).toBe(false);
    }
  });

  it("lets an owner do everything to others, but not to owners they cannot edit", () => {
    expect(memberActions("OWNER", 1, plain, 1)).toMatchObject({
      edit: true,
      remove: true,
      resetPassword: false,
      transfer: true,
    });
    expect(memberActions("OWNER", 1, admin, 1)).toMatchObject({ edit: true, transfer: true });
    // Another owner: removable and not a transfer target, role not editable (OWNER_PROTECTED).
    const coOwner = member({ userId: 9, role: "OWNER" });
    expect(memberActions("OWNER", 1, coOwner, 2)).toMatchObject({
      edit: false,
      remove: true,
      transfer: false,
    });
  });

  it("offers a password reset only for accounts the workspace manages (NOT_MANAGED)", () => {
    expect(memberActions("OWNER", 1, staff, 1).resetPassword).toBe(true);
    expect(memberActions("OWNER", 1, plain, 1).resetPassword).toBe(false);
    expect(memberActions("ADMIN", 3, staff, 1).resetPassword).toBe(true);
  });

  it("keeps an admin to plain members (ADMIN_PROTECTED, OWNER_PROTECTED)", () => {
    expect(hasAnyAction(memberActions("ADMIN", 3, owner, 1))).toBe(false);
    const otherAdmin = member({ userId: 8, role: "ADMIN" });
    expect(hasAnyAction(memberActions("ADMIN", 3, otherAdmin, 1))).toBe(false);
    expect(memberActions("ADMIN", 3, plain, 1)).toMatchObject({
      edit: true,
      remove: true,
      transfer: false,
    });
  });

  it("only the owner hands the workspace over", () => {
    expect(memberActions("ADMIN", 3, plain, 1).transfer).toBe(false);
    expect(memberActions("OWNER", 1, plain, 1).transfer).toBe(true);
  });

  it("lets a person leave from their own row, except the last owner (LAST_OWNER)", () => {
    expect(memberActions("ADMIN", 3, admin, 1)).toMatchObject({
      leave: true,
      leaveBlock: null,
      remove: false,
    });
    expect(memberActions("OWNER", 1, owner, 1)).toMatchObject({
      leave: false,
      leaveBlock: "LAST_OWNER",
    });
    expect(memberActions("OWNER", 1, owner, 2)).toMatchObject({ leave: true, leaveBlock: null });
  });

  it("does not let a staff account leave a company that manages it (ACCOUNT_MANAGED)", () => {
    const self = member({ userId: 3, role: "ADMIN", managed: true });
    expect(memberActions("ADMIN", 3, self, 1)).toMatchObject({
      leave: false,
      leaveBlock: "MANAGED",
    });
  });

  it("does not edit or remove oneself", () => {
    expect(memberActions("OWNER", 1, owner, 2)).toMatchObject({
      edit: false,
      remove: false,
      transfer: false,
    });
  });
});

describe("ownersOf", () => {
  it("counts the owners", () => {
    expect(ownersOf([owner, admin, plain])).toBe(1);
    expect(ownersOf([owner, member({ role: "OWNER" })])).toBe(2);
  });
});
