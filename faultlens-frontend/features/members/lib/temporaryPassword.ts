/**
 * A temporary password for a staff account, made in the browser (crypto.getRandomValues) and handed
 * over once. It follows the password policy (at least 8 characters, at most 72 UTF-8 bytes: it is
 * ASCII) and holds a lower case letter, an upper case letter, a digit and a symbol, so it also
 * passes the strength rules of the first sign-in. Letters that read alike (I l 1 O o 0) are left out
 * because the password is spoken or typed from a screen.
 */
const LOWER = "abcdefghijkmnpqrstuvwxyz";
const UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ";
const DIGITS = "23456789";
const SYMBOLS = "!@#$%&*?+=-_";
const ALL = LOWER + UPPER + DIGITS + SYMBOLS;

export const TEMPORARY_PASSWORD_LENGTH = 16;

/** A uniform integer in [0, max): rejection sampling, so the modulo does not favour small values. */
function randomBelow(max: number): number {
  const range = 0x1_0000_0000;
  const limit = range - (range % max);
  const buffer = new Uint32Array(1);
  do {
    crypto.getRandomValues(buffer);
  } while (buffer[0] >= limit);
  return buffer[0] % max;
}

function pick(alphabet: string): string {
  return alphabet[randomBelow(alphabet.length)];
}

export function generateTemporaryPassword(length = TEMPORARY_PASSWORD_LENGTH): string {
  const size = Math.max(length, 8);
  const chars = [pick(LOWER), pick(UPPER), pick(DIGITS), pick(SYMBOLS)];
  while (chars.length < size) chars.push(pick(ALL));
  // Fisher-Yates, so the guaranteed characters are not always the first four.
  for (let i = chars.length - 1; i > 0; i--) {
    const j = randomBelow(i + 1);
    [chars[i], chars[j]] = [chars[j], chars[i]];
  }
  return chars.join("");
}
