import { NextResponse } from "next/server";
import type { NextRequest } from "next/server";

/** Reachable without a session; "/" is the public landing page. */
const publicPaths = [
  "/",
  "/login",
  "/register",
  "/auth/callback",
  "/verify-email",
  "/confirm-email",
  "/confirm-email-change",
  "/cancel-email-change",
  "/confirm-account-deletion",
  "/forgot-password",
  "/reset-password",
  /** An invitation link: opened signed out (preview, register) and signed in (accept). */
  "/invite",
];

/** Bare project root (`/w/{workspace}/p/{project}`) lands on its overview. */
const PROJECT_ROOT_RE = /^\/w\/([^/]+)\/p\/([^/]+)\/?$/;

/** Mirrors features/auth/store/auth.store.ts. */
const SESSION_COOKIE = "faultlens_session";
const LEGACY_TOKEN_COOKIE = "faultlens_token";

/**
 * Whether the browser has an unexpired session: the marker cookie holds the epoch second its
 * refresh cookie expires. Not a verification (the refresh cookie is HttpOnly and scoped to the
 * API); it only spares an expired session a round trip, the API stays the authority.
 */
export function hasSession(request: NextRequest, nowSec = Math.floor(Date.now() / 1000)): boolean {
  const expiresAt = Number(request.cookies.get(SESSION_COOKIE)?.value);
  return Number.isFinite(expiresAt) && expiresAt > nowSec;
}

export function proxy(request: NextRequest) {
  const { pathname } = request.nextUrl;

  // Exclude static files and api routes (never treat /w/... workspace paths as static files).
  if (
    pathname.startsWith("/_next") ||
    pathname.startsWith("/api") ||
    pathname === "/favicon.ico" ||
    (!pathname.startsWith("/w/") && pathname.includes("."))
  ) {
    return NextResponse.next();
  }

  const signedIn = hasSession(request);

  // Signed-in users skip the landing page and sign-in/sign-up forms.
  // /dashboard redirects client-side to the tab's last used or first accessible project.
  if (pathname === "/login" || pathname === "/register" || pathname === "/") {
    if (signedIn) {
      return NextResponse.redirect(new URL("/dashboard", request.url));
    }
    return NextResponse.next();
  }

  // Protected paths (including /w/[workspace]/p/[project]/* and legacy project paths) need a session.
  if (!signedIn && !publicPaths.includes(pathname)) {
    const response = NextResponse.redirect(new URL("/login", request.url));
    response.cookies.delete(SESSION_COOKIE);
    response.cookies.delete(LEGACY_TOKEN_COOKIE);
    return response;
  }

  // Bare /w/{workspace}/p/{project} → /w/{workspace}/p/{project}/dashboard
  const projectRootMatch = PROJECT_ROOT_RE.exec(pathname);
  if (projectRootMatch) {
    const target = `/w/${projectRootMatch[1]}/p/${projectRootMatch[2]}/dashboard`;
    return NextResponse.redirect(new URL(target, request.url));
  }

  return NextResponse.next();
}

export const config = {
  matcher: [
    /*
     * Match all request paths except for the ones starting with:
     * - _next/static (static files)
     * - _next/image (image optimization files)
     * - favicon.ico (favicon file)
     */
    "/((?!_next/static|_next/image|favicon.ico).*)",
  ],
};
