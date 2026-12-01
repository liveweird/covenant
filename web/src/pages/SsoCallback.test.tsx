import { StrictMode } from "react";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import { BrowserRouter, Route, Routes, useLocation } from "react-router-dom";
import { MantineProvider } from "@mantine/core";
import { render, screen, waitFor } from "../test/render";
import { jsonResponse } from "../test/http";
import { clearSession, persistSession } from "../api/session";
import SessionBoundary from "../components/SessionBoundary";
import { theme } from "../theme";
import { replaceBrowserLocation } from "../utils/browserLocation";
import SsoCallback from "./SsoCallback";

vi.mock("../utils/browserLocation", () => ({ replaceBrowserLocation: vi.fn() }));

const SESSION = {
  token: "access-sso",
  expiresAt: 1,
  refreshToken: "refresh-sso",
  refreshExpiresAt: 2,
  userId: 9,
  roles: [],
  disabledFeatures: [],
  language: "en" as const,
  hasPassword: false,
};

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname + location.search + location.hash}</output>;
}

function renderCallback(hash = "#code=hand-off-1") {
  window.history.replaceState(null, "", `/login/sso${hash}`);
  return render(
    <StrictMode>
      <MantineProvider env="test" theme={theme}>
        <BrowserRouter>
          <SessionBoundary>
            <Routes>
              <Route path="/login/sso" element={<><SsoCallback /><LocationProbe /></>} />
              <Route path="*" element={<LocationProbe />} />
            </Routes>
          </SessionBoundary>
        </BrowserRouter>
      </MantineProvider>
    </StrictMode>,
  );
}

describe("SsoCallback", () => {
  beforeEach(() => vi.stubGlobal("fetch", vi.fn()));
  afterEach(() => {
    vi.unstubAllGlobals();
    sessionStorage.clear();
  });
  const fetchMock = () => vi.mocked(globalThis.fetch);

  test("exchanges once in StrictMode, scrubs the fragment and restores the safe saved path", async () => {
    fetchMock().mockResolvedValue(jsonResponse(200, SESSION));
    sessionStorage.setItem("covenant.sso.returnTo", JSON.stringify({
      pathname: "/contracts", search: "?page=2", hash: "#row",
    }));
    renderCallback();

    await waitFor(() => expect(replaceBrowserLocation).toHaveBeenCalledWith("/contracts?page=2#row"));
    expect(fetchMock()).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock().mock.calls[0];
    expect(url).toBe("/api/v1/login/sso/exchange");
    expect(JSON.parse((init as { body: string }).body)).toEqual({ code: "hand-off-1" });
    expect(localStorage.getItem("covenant.auth.token")).toBe("access-sso");
    expect(sessionStorage.getItem("covenant.sso.returnTo")).toBeNull();
  });

  test("strips the one-time code before a pending exchange resolves", async () => {
    fetchMock().mockReturnValue(new Promise(() => undefined));
    renderCallback();
    await waitFor(() => expect(screen.getByTestId("location")).toHaveTextContent(/^\/login\/sso$/));
  });

  test("rejects an external saved return location", async () => {
    fetchMock().mockResolvedValue(jsonResponse(200, SESSION));
    sessionStorage.setItem("covenant.sso.returnTo", JSON.stringify({ pathname: "//evil.example/steal" }));
    renderCallback();
    await waitFor(() => expect(replaceBrowserLocation).toHaveBeenCalledWith("/"));
  });

  test("returns to sign-in when another session boundary overtakes the exchange", async () => {
    let respond!: (response: Response) => void;
    fetchMock().mockReturnValue(new Promise<Response>((resolve) => { respond = resolve; }));
    renderCallback();
    await waitFor(() => expect(fetchMock()).toHaveBeenCalledTimes(1));
    clearSession();
    respond(jsonResponse(200, SESSION));
    await waitFor(() => expect(screen.getByTestId("location")).toHaveTextContent(/^\/login$/));
    expect(localStorage.getItem("covenant.auth.token")).toBeNull();
  });

  test("a session-boundary remount leaves the scrubbed callback instead of showing an invalid link", async () => {
    fetchMock().mockReturnValue(new Promise(() => undefined));
    renderCallback();
    await waitFor(() => expect(fetchMock()).toHaveBeenCalledTimes(1));

    persistSession({ ...SESSION, token: "other-access", refreshToken: "other-refresh", userId: 12 });

    await waitFor(() => expect(screen.getByTestId("location")).toHaveTextContent(/^\/login$/));
    expect(screen.queryByText(/sign-in link is no longer valid/i)).not.toBeInTheDocument();
  });

  test("401 reports an invalid hand-off and offers the sign-in page", async () => {
    fetchMock().mockResolvedValue(jsonResponse(401, { title: "Unauthorized", status: 401 }));
    renderCallback();
    expect(await screen.findByText(/sign-in link is no longer valid/i)).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Back to sign in" })).toHaveAttribute("href", "/login");
  });

  test.each(["", "#code=", "#other=1"])("a missing code (%s) does not call the exchange", async (hash) => {
    renderCallback(hash);
    expect(await screen.findByText(/sign-in link is no longer valid/i)).toBeInTheDocument();
    expect(fetchMock()).not.toHaveBeenCalled();
  });
});
