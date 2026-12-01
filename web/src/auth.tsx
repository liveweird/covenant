/* eslint-disable react-refresh/only-export-components */
// -- the auth store helpers (signIn/signOut/useAuthed) live beside the route guards on purpose; a mixed file opts out of fast-refresh, which is fine for this rarely-edited module
import { useSyncExternalStore, type ReactElement } from "react";
import { Navigate, Outlet, useLocation } from "react-router-dom";
import { getToken, isAdmin, ROLES_KEY, TOKEN_KEY } from "./api/session";

const listeners = new Set<() => void>();

function subscribe(cb: () => void): () => void {
  const onStorage = (e: StorageEvent) => {
    if (e.key === TOKEN_KEY || e.key === ROLES_KEY || e.key === null) cb();
  };
  window.addEventListener("storage", onStorage);
  listeners.add(cb);
  return () => {
    window.removeEventListener("storage", onStorage);
    listeners.delete(cb);
  };
}

export function notifyAuthChange(): void {
  listeners.forEach((cb) => cb());
}

let pendingSignedOutBanner = false;
const SIGNED_OUT_KEY = "covenant.signedOut";

export function flagSignedOut(): void {
  pendingSignedOutBanner = true;
}

/** Preserve the notice across the provider's top-level sign-out round trip. */
export function persistSignedOut(): void {
  try {
    sessionStorage.setItem(SIGNED_OUT_KEY, "1");
  } catch {
    // Blocked storage only loses the notice; local sign-out has already completed.
  }
}

export function hasPendingSignedOut(): boolean {
  if (pendingSignedOutBanner) return true;
  try {
    return sessionStorage.getItem(SIGNED_OUT_KEY) === "1";
  } catch {
    return false;
  }
}

export function consumeSignedOut(): boolean {
  const v = hasPendingSignedOut();
  pendingSignedOutBanner = false;
  try {
    sessionStorage.removeItem(SIGNED_OUT_KEY);
  } catch {
    // The in-memory notice is still consumed when storage is unavailable.
  }
  return v;
}

function useAuth(): { token: string | null; isAuthenticated: boolean } {
  const token = useSyncExternalStore(subscribe, getToken, () => null);
  return { token, isAuthenticated: token !== null };
}

/** Subscribe to role updates published by silent refresh and other browser tabs. */
export function useAdmin(): boolean {
  return useSyncExternalStore(subscribe, isAdmin, () => false);
}

type LocationStateWithFrom = { from?: { pathname?: string; search?: string; hash?: string } } | null;

export function internalReturnLocation(state: unknown): string {
  const typed = state as LocationStateWithFrom;
  const from = typed?.from;
  const pathname = from?.pathname;
  const hasControl = (value: string) => Array.from(value).some((character) => {
    const code = character.codePointAt(0) ?? 0;
    return code < 32 || code === 127;
  });
  if (
    typeof pathname !== "string"
    || !pathname.startsWith("/")
    || pathname.startsWith("//")
    || pathname.includes("\\")
    || hasControl(pathname)
  ) return "/";
  const rawSearch = from?.search;
  const rawHash = from?.hash;
  const search = typeof rawSearch === "string"
    && (rawSearch === "" || rawSearch.startsWith("?"))
    && !hasControl(rawSearch) ? rawSearch : "";
  const hash = typeof rawHash === "string"
    && (rawHash === "" || rawHash.startsWith("#"))
    && !hasControl(rawHash) ? rawHash : "";
  return `${pathname}${search}${hash}`;
}

export function RequireAuth(): ReactElement {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  if (!isAuthenticated) {
    return <Navigate to="/login" state={{ from: location }} replace />;
  }
  return <Outlet />;
}

/**
 * The ADMIN-only route element (wraps the user-management routes in App.tsx): a regular user is sent
 * home instead of watching the page 403. UX only — the server's `requireAdmin` is the rule; the pages'
 * queries additionally stay `enabled: isAdmin()` so no request fires for a redirected caller.
 */
export function RequireAdmin(): ReactElement {
  if (!useAdmin()) return <Navigate to="/" replace />;
  return <Outlet />;
}

export function RedirectIfAuthed({ children }: { children: ReactElement }): ReactElement {
  const { isAuthenticated } = useAuth();
  const location = useLocation();
  if (isAuthenticated) {
    return <Navigate to={internalReturnLocation(location.state)} replace />;
  }
  return children;
}
