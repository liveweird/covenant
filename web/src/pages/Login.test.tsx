import { Suspense } from "react";
import { afterEach, beforeEach, describe, expect, test, vi } from "vitest";
import userEvent from "@testing-library/user-event";
import { act, renderWithProviders, screen, waitFor } from "../test/render";
import { jsonResponse } from "../test/http";
import { Route, Routes, useLocation } from "react-router-dom";
import { flagSignedOut } from "../auth";
import Login from "./Login";

function DestinationProbe() {
  const location = useLocation();
  return <div>{`${location.pathname}${location.search}${location.hash}`}</div>;
}

const SESSION = {
  token: "access-1",
  expiresAt: 1,
  refreshToken: "refresh-1",
  refreshExpiresAt: 2,
  userId: 7,
  roles: [],
};

describe("Login", () => {
  const authFetch = vi.fn();
  let loginOptionsResponse: Response;

  beforeEach(() => {
    authFetch.mockReset();
    loginOptionsResponse = jsonResponse(200, { sso: null });
    vi.stubGlobal("fetch", vi.fn((input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input) === "/api/v1/login/options") return Promise.resolve(loginOptionsResponse);
      return authFetch(input, init);
    }));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  const fetchMock = () => authFetch;

  async function submit(email = "user@test.example", password = "correct-horse") {
    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Email"), email);
    await user.type(screen.getByLabelText("Password"), password);
    await user.click(screen.getByRole("button", { name: "Sign in" }));
  }

  test("client-side validation blocks an empty submit without a request", async () => {
    renderWithProviders(<Login />, { route: "/login" });
    const user = userEvent.setup();
    await user.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByText("Enter a valid email")).toBeInTheDocument();
    expect(screen.getByText("Password is required")).toBeInTheDocument();
    expect(fetchMock()).not.toHaveBeenCalled();
  });

  test("offers configured SSO above the password form and preserves the deep link", async () => {
    loginOptionsResponse = jsonResponse(200, { sso: { label: "Okta" } });
    renderWithProviders(<Login />, {
      route: "/login",
      state: { from: { pathname: "/contracts", search: "?type=OPENAPI", hash: "#quality" } },
    });

    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Sign in with Okta" }));
    expect(JSON.parse(sessionStorage.getItem("covenant.sso.returnTo")!)).toEqual({
      pathname: "/contracts", search: "?type=OPENAPI", hash: "#quality",
    });
  });

  test("shows a coarse provider error once and removes it from the URL", async () => {
    loginOptionsResponse = jsonResponse(200, { sso: { label: "Okta" } });
    renderWithProviders(
      <Routes>
        <Route path="/login" element={<><Login /><DestinationProbe /></>} />
      </Routes>,
      { route: "/login#sso_error=not_allowed" },
    );
    expect(await screen.findByText("This account cannot sign in through single sign-on. Use your password or contact an administrator.")).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText("/login")).toBeInTheDocument());
  });

  test("password fallback after an SSO error restores and consumes the saved return target", async () => {
    sessionStorage.setItem("covenant.sso.returnTo", JSON.stringify({
      pathname: "/contracts", search: "?page=2", hash: "#quality",
    }));
    loginOptionsResponse = jsonResponse(200, { sso: { label: "Okta" } });
    fetchMock().mockResolvedValueOnce(jsonResponse(200, SESSION));
    renderWithProviders(
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route path="/contracts" element={<DestinationProbe />} />
      </Routes>,
      { route: "/login#sso_error=failed" },
    );
    await screen.findByText(/Single sign-on could not be completed/);
    await submit();
    expect(await screen.findByText("/contracts?page=2#quality")).toBeInTheDocument();
    expect(sessionStorage.getItem("covenant.sso.returnTo")).toBeNull();
  });

  test("a successful login persists the session", async () => {
    fetchMock().mockResolvedValueOnce(jsonResponse(200, SESSION));
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    await waitFor(() => expect(localStorage.getItem("covenant.auth.token")).toBe("access-1"));
  });

  test("a speculative login render cannot consume the signed-out notice before commit", async () => {
    let release!: () => void;
    let ready = false;
    const gate = new Promise<void>((resolve) => { release = resolve; });
    function SuspendUntilReady() {
      if (!ready) throw gate;
      return null;
    }

    flagSignedOut();
    const login = renderWithProviders(
      <Suspense fallback={<p>loading login</p>}>
        <Login />
        <SuspendUntilReady />
      </Suspense>,
      { route: "/login" },
    );
    expect(screen.getByText("loading login")).toBeInTheDocument();

    await act(async () => {
      ready = true;
      release();
      await gate;
    });

    expect(screen.getByText("You've been signed out.")).toBeInTheDocument();

    login.unmount();
    renderWithProviders(<Login />, { route: "/login" });
    expect(screen.queryByText("You've been signed out.")).not.toBeInTheDocument();
  });

  test("a successful login restores the deep link's query string and hash", async () => {
    fetchMock().mockResolvedValueOnce(jsonResponse(200, SESSION));
    renderWithProviders(
      <Routes>
        <Route path="/login" element={<Login />} />
        <Route path="/contracts" element={<DestinationProbe />} />
      </Routes>,
      { route: "/login", state: { from: { pathname: "/contracts", search: "?type=OPENAPI", hash: "#quality-probe" } } },
    );
    await submit();
    expect(await screen.findByText("/contracts?type=OPENAPI#quality-probe")).toBeInTheDocument();
  });

  test("401 shows the invalid-credentials message", async () => {
    fetchMock().mockResolvedValueOnce(jsonResponse(401, { title: "Unauthorized", status: 401 }));
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    expect(await screen.findByText("Invalid email or password")).toBeInTheDocument();
  });

  test("429 shows a neutral temporary sign-in limit", async () => {
    fetchMock().mockResolvedValueOnce(jsonResponse(429, { title: "Too Many Requests", status: 429 }));
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    expect(await screen.findByText(/Sign-in is temporarily limited/)).toBeInTheDocument();
  });

  test("an unexpected status shows the generic status message", async () => {
    fetchMock().mockResolvedValueOnce(jsonResponse(500, { title: "Internal Server Error", status: 500 }));
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    expect(await screen.findByText("Login failed (500)")).toBeInTheDocument();
  });

  test("a network failure shows the generic connectivity message", async () => {
    fetchMock().mockRejectedValueOnce(new Error("offline"));
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    expect(
      await screen.findByText("Login failed. Check your connection and try again."),
    ).toBeInTheDocument();
  });

  test("an MFA challenge switches to the code step; the verified code signs in", async () => {
    fetchMock()
      .mockResolvedValueOnce(
        jsonResponse(200, { mfaRequired: true, challengeId: "ch-9", expiresAt: 99 }),
      )
      .mockResolvedValueOnce(
        jsonResponse(200, {
          token: "t", expiresAt: 1, refreshToken: "r", refreshExpiresAt: 2, userId: 7,
          roles: [], disabledFeatures: [], language: "en",
        }),
      );
    const user = userEvent.setup();
    renderWithProviders(<Login />, { route: "/login" });
    await submit();

    // The card switched to the PIN step — no session yet.
    expect(await screen.findByText("Enter your sign-in code")).toBeInTheDocument();
    expect(localStorage.getItem("covenant.auth.token")).toBeNull();

    const pin = screen.getAllByRole("textbox");
    for (let i = 0; i < 6; i += 1) await user.type(pin[i], String(i + 1));
    await user.click(screen.getByRole("button", { name: "Verify code" }));

    await waitFor(() => expect(localStorage.getItem("covenant.auth.token")).toBe("t"));
    const [url, init] = fetchMock().mock.calls.at(-1)!;
    expect(url).toBe("/api/v1/login/mfa");
    expect(JSON.parse((init as { body: string }).body)).toEqual({
      challengeId: "ch-9",
      code: "123456",
    });
  });

  test("a wrong code shows the invalid-code message and stays on the PIN step", async () => {
    fetchMock()
      .mockResolvedValueOnce(
        jsonResponse(200, { mfaRequired: true, challengeId: "ch-9", expiresAt: 99 }),
      )
      .mockResolvedValueOnce(jsonResponse(401, { title: "Unauthorized", status: 401 }));
    const user = userEvent.setup();
    renderWithProviders(<Login />, { route: "/login" });
    await submit();
    await screen.findByText("Enter your sign-in code");

    const pin = screen.getAllByRole("textbox");
    for (let i = 0; i < 6; i += 1) await user.type(pin[i], "0");
    await user.click(screen.getByRole("button", { name: "Verify code" }));

    expect(
      await screen.findByText("That code is invalid or has expired. Sign in again to get a new one."),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Verify code" })).toBeInTheDocument();
  });

  test("links to the self-service password reset", () => {
    renderWithProviders(<Login />, { route: "/login" });
    expect(screen.getByRole("link", { name: /forgot password/i })).toHaveAttribute(
      "href",
      "/reset-password",
    );
  });
});
