import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { Link as RouterLink, useLocation, useNavigate } from "react-router-dom";
import { Alert, Anchor, Stack } from "@mantine/core";
import { exchangeSsoCode, SessionChangedError, takeSsoReturnState } from "../api/auth";
import { ApiError } from "../api/http";
import { getSessionSnapshot, getToken, isSessionCurrent, persistSession } from "../api/session";
import { internalReturnLocation, notifyAuthChange } from "../auth";
import AuthCard from "../components/AuthCard";
import LoadingBlock from "../components/LoadingBlock";
import { replaceBrowserLocation } from "../utils/browserLocation";
import { saveErrorMessage } from "../utils/saveError";

/** Consumes the fragment hand-off exactly once, including under React StrictMode. */
export default function SsoCallback() {
  const { t } = useTranslation();
  const location = useLocation();
  const navigate = useNavigate();
  const [code] = useState(() => new URLSearchParams(location.hash.slice(1)).get("code") ?? "");
  const [error, setError] = useState<string | null>(null);
  const started = useRef(false);
  const mounted = useRef(false);

  useEffect(() => {
    mounted.current = true;
    if (!started.current) {
      started.current = true;
      navigate({ pathname: location.pathname }, { replace: true });
      if (code) {
        const requestSession = getSessionSnapshot();
        exchangeSsoCode(code).then(
          (session) => {
            if (!mounted.current) return;
            if (!isSessionCurrent(requestSession)) {
              navigate("/login", { replace: true });
              return;
            }
            // Resolve the one-time destination before publication. The provider already caused a
            // top-level round trip, so a replace is appropriate and avoids a SessionBoundary
            // remount racing React Router on this now-scrubbed callback route.
            const destination = internalReturnLocation(takeSsoReturnState(true));
            persistSession(session);
            notifyAuthChange();
            replaceBrowserLocation(destination);
          },
          (err: unknown) => {
            if (!mounted.current) return;
            if (err instanceof SessionChangedError) {
              navigate("/login", { replace: true });
              return;
            }
            setError(
              err instanceof ApiError && err.status === 401
                ? t("auth.ssoLinkInvalid")
                : err instanceof ApiError && err.status === 429
                  ? t("auth.ssoExchangeThrottled")
                  : saveErrorMessage(err, t, { failed: "auth.ssoCallbackFailed" }),
            );
          },
        );
      } else if (getToken()) {
        // A concurrent login can remount SessionBoundary while this tab's exchange is pending.
        // The fragment was already scrubbed; leave the callback and let the login guard route
        // the now-authenticated browser instead of reporting a false expired-code error.
        navigate("/login", { replace: true });
      }
    }
    return () => { mounted.current = false; };
  }, [code, location.pathname, navigate, t]);

  const failure = error ?? (code ? null : t("auth.ssoLinkInvalid"));
  return (
    <AuthCard title={t("auth.ssoCallbackTitle")}>
      {failure ? (
        <Stack>
          <Alert color="red" variant="light">{failure}</Alert>
          <Anchor component={RouterLink} to="/login" size="sm" ta="center">
            {t("auth.backToSignIn")}
          </Anchor>
        </Stack>
      ) : <LoadingBlock />}
    </AuthCard>
  );
}
