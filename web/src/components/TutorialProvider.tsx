import { lazy, Suspense, useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { Button, Modal, SimpleGrid, Stack, Title } from "@mantine/core";
import { IconPlayerPlay } from "@tabler/icons-react";
import { useTranslation } from "react-i18next";
import { useLocation, useNavigate } from "react-router-dom";
import { TutorialContext } from "../tutorials/context";
import { appTour, featureTutorials, type TutorialStep } from "../tutorials/definitions";
import type { NavSection } from "../utils/navigation";
import ErrorBoundary from "./ErrorBoundary";
import classes from "./Tutorial.module.css";

const TutorialRunner = lazy(() => import("./TutorialRunner"));

type Launch = { path: string; steps: readonly TutorialStep[]; awaitingNavigation: boolean };

export default function TutorialProvider({ children, sections }: {
  children: ReactNode;
  sections: readonly NavSection[];
}) {
  const { t } = useTranslation();
  const location = useLocation();
  const path = location.pathname.replace(/\/$/, "") || "/";
  const navigate = useNavigate();
  const [libraryOpen, setLibraryOpen] = useState(false);
  const [launch, setLaunch] = useState<Launch | null>(null);
  const [locationKey, setLocationKey] = useState(location.key);
  const origin = useRef<HTMLButtonElement | null>(null);
  const previous = useRef({ locationKey: location.key, active: false });
  const allowed = new Set(sections.flatMap((section) => section.items.map((leaf) => leaf.to)));

  // Only a library selection can carry a launch across navigation. Back, Forward and
  // other route changes dismiss the current walkthrough.
  if (locationKey !== location.key) {
    setLocationKey(location.key);
    setLibraryOpen(false);
    setLaunch(launch?.awaitingNavigation && launch.path === path ? { ...launch, awaitingNavigation: false } : null);
  }

  const restoreFocus = useCallback(() => {
    const trigger = origin.current;
    requestAnimationFrame(() => {
      if (trigger?.isConnected) trigger.focus({ preventScroll: true });
    });
  }, []);

  useEffect(() => {
    const from = previous.current;
    const active = libraryOpen || launch !== null;
    previous.current = { locationKey: location.key, active };
    if (from.locationKey !== location.key && from.active && !active) restoreFocus();
  }, [launch, libraryOpen, location.key, restoreFocus]);

  function closeLibrary() {
    setLibraryOpen(false);
    restoreFocus();
  }

  const closeTutorial = useCallback(() => {
    setLaunch(null);
    restoreFocus();
  }, [restoreFocus]);

  useEffect(() => {
    if (!launch) return;
    // The launcher may still have focus while the lazy runner loads or Joyride starts
    // its focus trap. Escape also works during that interval.
    const dismiss = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      event.preventDefault();
      event.stopPropagation();
      closeTutorial();
    };
    window.addEventListener("keydown", dismiss, true);
    return () => window.removeEventListener("keydown", dismiss, true);
  }, [launch, closeTutorial]);

  function startFeature(to: string) {
    const steps = allowed.has(to) ? featureTutorials[to] : undefined;
    if (!steps) return;
    setLibraryOpen(false);
    setLaunch({ path: to, steps, awaitingNavigation: to !== path });
    if (to !== path) void navigate(to);
  }

  const startCurrent = allowed.has(path) && featureTutorials[path] ? (trigger: HTMLButtonElement) => {
    origin.current = trigger;
    startFeature(path);
  } : undefined;
  const running = launch && !launch.awaitingNavigation && (launch.steps === appTour || allowed.has(path));
  const closeButtonProps = { "aria-label": t("common.action.close") };

  return (
    <TutorialContext.Provider value={{
      openLibrary: (trigger) => {
        origin.current = trigger;
        setLibraryOpen(true);
      },
      startCurrent,
      active: libraryOpen || launch !== null,
    }}>
      {children}
      {libraryOpen && (
        <Modal opened onClose={closeLibrary} title={t("tutorials.label")} size="xl" centered
          returnFocus={false} closeButtonProps={closeButtonProps}>
          <Stack gap="lg" align="stretch">
            <Button
              data-autofocus
              className={classes.quickTour}
              leftSection={<IconPlayerPlay size={16} aria-hidden />}
              onClick={() => {
                setLibraryOpen(false);
                setLaunch({ path, steps: appTour, awaitingNavigation: false });
              }}
            >
              {t("tutorials.quickTour")}
            </Button>
            <SimpleGrid cols={{ base: 1, sm: sections.length }} spacing="lg">
              {sections.map(({ label, items }) => (
                <Stack key={label} gap={4}>
                  <Title order={3} size="sm" mb={4}>{t(label)}</Title>
                  {items.map((leaf) => (
                    <Button
                      key={leaf.to}
                      variant="subtle"
                      color="gray"
                      size="compact-sm"
                      justify="flex-start"
                      classNames={{ root: classes.guide, label: classes.guideLabel }}
                      onClick={() => startFeature(leaf.to)}
                    >
                      {t(leaf.label)}
                    </Button>
                  ))}
                </Stack>
              ))}
            </SimpleGrid>
          </Stack>
        </Modal>
      )}
      {running && (
        <ErrorBoundary fallback={<Modal opened onClose={closeTutorial} closeButtonProps={closeButtonProps}
          returnFocus={false} title={t("common.errorBoundary.title")}>
          {t("common.errorBoundary.message")}
        </Modal>}>
          <Suspense fallback={null}>
            <TutorialRunner
              definitions={launch.steps}
              feature={launch.steps !== appTour}
              pathname={location.pathname}
              onClose={closeTutorial}
            />
          </Suspense>
        </ErrorBoundary>
      )}
    </TutorialContext.Provider>
  );
}
