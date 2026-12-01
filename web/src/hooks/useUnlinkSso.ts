import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../api/http";
import { unlinkUserSso, type UserResponse } from "../api/users";
import { saveErrorMessage } from "../utils/saveError";
import { showSuccessToast } from "../utils/toast";

export function useUnlinkSso() {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [target, setTarget] = useState<UserResponse | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  function request(user: UserResponse) {
    setError(null);
    setTarget(user);
  }

  async function confirm() {
    if (!target) return;
    setError(null);
    setPending(true);
    try {
      await unlinkUserSso(target.id);
      setTarget(null);
      showSuccessToast(t("users.toast.ssoUnlinked"));
      await queryClient.invalidateQueries({ queryKey: ["users"] });
    } catch (err) {
      setError(saveErrorMessage(err, t, {
        notFound: "users.unlinkGone",
        conflict: "users.unlinkNeedsPassword",
        failedStatus: "common.error.actionFailedStatus",
        failed: "common.error.actionFailed",
      }));
      if (err instanceof ApiError && err.status === 404) {
        void queryClient.invalidateQueries({ queryKey: ["users"] });
      }
    } finally {
      setPending(false);
    }
  }

  return {
    target,
    error,
    pending,
    request,
    clearTarget: () => setTarget(null),
    confirm,
  };
}
