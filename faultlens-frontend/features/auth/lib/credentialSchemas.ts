import { z } from "zod";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  USERNAME_PATTERN,
  isReservedUsername,
  utf8ByteLength,
} from "./validation";

/**
 * The username and password rules of a new account, once: the sign-up form and the form that makes
 * an account from an invitation both use them. Messages are keys of the "validation" namespace.
 */
export const usernameSchema = z
  .string()
  .trim()
  .min(1, "usernameRequired")
  .transform((value) => value.toLowerCase())
  .refine((value) => USERNAME_PATTERN.test(value), "usernameInvalid")
  .refine((value) => !isReservedUsername(value), "usernameReserved");

export const newPasswordSchema = z
  .string()
  .min(MIN_PASSWORD_LENGTH, "passwordMin")
  .refine((value) => utf8ByteLength(value) <= MAX_PASSWORD_BYTES, "passwordMaxBytes");

/** Check for an object with `password` and `confirmPassword`: `.refine(passwordsMatch, passwordsMismatch)`. */
export const passwordsMatch = (data: { password: string; confirmPassword: string }) =>
  data.password === data.confirmPassword;

export const passwordsMismatch = { message: "passwordMismatch", path: ["confirmPassword"] };
