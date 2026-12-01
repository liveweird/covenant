// Auth flows — login and logout (transport in ./http, session state in ./session).

import { API_BASE, ApiError, safeJson, timeoutSignal } from "./http";
import type { components, paths } from "./schema";
import { clearSession, getSessionSnapshot, isSessionCurrent, persistSession } from "./session";

export class SessionChangedError extends Error {
  constructor() {
    super("The browser session changed while sign-in was pending");
  }
}

type LoginBody = paths["/api/v1/login"]["post"]["requestBody"]["content"]["application/json"];
// Tokens, or (MFA-enabled accounts) a second-factor challenge — discriminate via isMfaChallenge.
type LoginOk = paths["/api/v1/login"]["post"]["responses"]["200"]["content"]["application/json"];
type LoginSuccess = components["schemas"]["LoginResponse"];
export type MfaChallenge = components["schemas"]["MfaChallengeResponse"];

export function isMfaChallenge(data: LoginOk): data is MfaChallenge {
  return "mfaRequired" in data;
}

export async function login(credentials: LoginBody): Promise<LoginOk> {
  const requestSession = getSessionSnapshot();
  const res = await fetch(`${API_BASE}/api/v1/login`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(credentials),
    signal: timeoutSignal(),
  });
  if (!res.ok) throw new ApiError(res.status, await safeJson(res));
  const data = (await res.json()) as LoginOk;
  // An MFA challenge carries no tokens — the session starts only after verifyMfa.
  if (!isMfaChallenge(data) && isSessionCurrent(requestSession)) persistSession(data);
  return data;
}

type MfaVerifyBody =
  paths["/api/v1/login/mfa"]["post"]["requestBody"]["content"]["application/json"];

/**
 * Second login step for MFA-enabled accounts: exchanges the challenge id + emailed 6-digit
 * code for the ordinary token pair (persisted like a login). Throws ApiError on 401
 * (invalid/expired code) or 429 (rate-limited).
 */
export async function verifyMfa(challengeId: string, code: string): Promise<LoginSuccess> {
  const requestSession = getSessionSnapshot();
  const body: MfaVerifyBody = { challengeId, code };
  const res = await fetch(`${API_BASE}/api/v1/login/mfa`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
    signal: timeoutSignal(),
  });
  if (!res.ok) throw new ApiError(res.status, await safeJson(res));
  const data = (await res.json()) as LoginSuccess;
  if (isSessionCurrent(requestSession)) persistSession(data);
  return data;
}

type PasswordResetBody =
  paths["/api/v1/password-reset"]["post"]["requestBody"]["content"]["application/json"];

/**
 * Self-service password reset. Always 202 for a well-formed request (no account enumeration);
 * throws ApiError on 429 (one request per minute per address) or 503 (deployment without email).
 */
export async function requestPasswordReset(email: string): Promise<void> {
  const body: PasswordResetBody = { email };
  const res = await fetch(`${API_BASE}/api/v1/password-reset`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
    signal: timeoutSignal(),
  });
  if (!res.ok) throw new ApiError(res.status, await safeJson(res));
}

function httpUrlOrNull(value: unknown): string | null {
  if (typeof value !== "string") return null;
  try {
    const { protocol } = new URL(value);
    return protocol === "https:" || protocol === "http:" ? value : null;
  } catch {
    return null;
  }
}

/** Decode only enough of our own refresh token to choose the SSO logout recovery path. */
function isSsoRefreshToken(token: string): boolean {
  const payload = token.split(".")[1];
  if (!payload) return false;
  try {
    const claims = JSON.parse(atob(payload.replaceAll("-", "+").replaceAll("_", "/"))) as {
      sid?: unknown;
      ssoVersion?: unknown;
    } | null;
    return typeof claims?.sid === "string" && typeof claims.ssoVersion === "number";
  } catch {
    return false;
  }
}

export async function logout(): Promise<string | null> {
  const session = getSessionSnapshot();
  const { token, refreshToken } = session;
  // Invalidate the captured session before waiting for the best-effort server revocation. A
  // subsequent login owns a new generation and cannot be erased when this delayed call settles.
  clearSession();
  const signedOutSession = getSessionSnapshot();
  if (!token) return null;
  try {
    const signal = timeoutSignal();
    const revoke = (accessToken: string) => fetch(`${API_BASE}/api/v1/logout`, {
      method: "POST",
      headers: { Authorization: `Bearer ${accessToken}`, "Content-Type": "application/json" },
      // Include the refresh token so an explicit logout revokes it too, not just the access token.
      body: JSON.stringify({ refreshToken }),
      signal,
    });
    let res = await revoke(token);
    if (res.status === 401 && refreshToken && isSsoRefreshToken(refreshToken)) {
      const refreshed = await fetch(`${API_BASE}/api/v1/refresh`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ refreshToken }),
        signal,
      });
      if (!refreshed.ok) return null;
      const body = await safeJson(refreshed) as Partial<LoginSuccess> | null;
      if (typeof body?.token !== "string" || !body.token) return null;
      res = await revoke(body.token);
    }
    if (res.status === 200 && res.headers.get("Content-Type")?.includes("json")) {
      const body = await safeJson(res) as { endSessionUrl?: unknown } | null;
      return isSessionCurrent(signedOutSession)
        ? httpUrlOrNull(body?.endSessionUrl)
        : null;
    }
  } catch {
    // Best-effort revoke: offline/timeout must not block the LOCAL sign-out — a rejected
    // fetch skipping clearSession would leave the user apparently signed in.
  }
  return null;
}

export type LoginOptions = { sso: { label: string } | null };

export async function loginOptions(): Promise<LoginOptions> {
  const res = await fetch(`${API_BASE}/api/v1/login/options`, { signal: timeoutSignal() });
  if (!res.ok) throw new ApiError(res.status, await safeJson(res));
  return (await res.json()) as LoginOptions;
}

export async function exchangeSsoCode(code: string): Promise<LoginSuccess> {
  const requestSession = getSessionSnapshot();
  const res = await fetch(`${API_BASE}/api/v1/login/sso/exchange`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ code }),
    signal: timeoutSignal(),
  });
  if (!isSessionCurrent(requestSession)) throw new SessionChangedError();
  if (!res.ok) {
    const body = await safeJson(res);
    if (!isSessionCurrent(requestSession)) throw new SessionChangedError();
    throw new ApiError(res.status, body);
  }
  const data = (await res.json()) as LoginSuccess;
  if (!isSessionCurrent(requestSession)) throw new SessionChangedError();
  return data;
}

const SSO_RETURN_KEY = "covenant.sso.returnTo";

export function startSsoLogin(from?: { pathname?: unknown; search?: unknown; hash?: unknown } | null): void {
  try {
    if (from && typeof from === "object") {
      sessionStorage.setItem(SSO_RETURN_KEY, JSON.stringify({
        pathname: from.pathname,
        search: from.search,
        hash: from.hash,
      }));
    } else {
      sessionStorage.removeItem(SSO_RETURN_KEY);
    }
  } catch {
    // Blocked storage only loses the post-login return location.
  }
  window.location.assign(`${API_BASE}/api/v1/login/sso/start`);
}

export function takeSsoReturnState(consume: boolean): unknown {
  try {
    const raw = sessionStorage.getItem(SSO_RETURN_KEY);
    if (consume) sessionStorage.removeItem(SSO_RETURN_KEY);
    return raw === null ? null : { from: JSON.parse(raw) as unknown };
  } catch {
    return null;
  }
}
