import { lazy, Suspense } from "react";
import { ActionIcon, AppShell, Box, Burger, Divider, Flex, Group, NavLink, ScrollArea, Text, Tooltip } from "@mantine/core";
import { useDisclosure } from "@mantine/hooks";
import { IconLayoutSidebarLeftCollapse, IconLayoutSidebarLeftExpand } from "@tabler/icons-react";
import { Link as RouterLink, Outlet, Route, Routes, useLocation } from "react-router-dom";
import { useTranslation } from "react-i18next";
import { RedirectIfAuthed, RequireAdmin, RequireAuth, useAdmin } from "./auth";
import BrandLogo from "./components/BrandLogo";
import CommandPalette from "./components/CommandPalette";
import NotificationsButton from "./components/NotificationsButton";
import LoadingBlock from "./components/LoadingBlock";
import TutorialButton from "./components/TutorialButton";
import TutorialProvider from "./components/TutorialProvider";
import UserMenu from "./components/UserMenu";
import VersionStamp from "./components/VersionStamp";
import { RouteErrorBoundary } from "./components/ErrorBoundary";
import { activeNavPath, visibleSections, type NavLeaf, type NavSection } from "./utils/navigation";
import { isBoolean, useStoredState } from "./hooks/useStoredState";
import classes from "./theme.module.css";

const Login = lazy(() => import("./pages/Login"));
const SsoCallback = lazy(() => import("./pages/SsoCallback"));
const Hierarchy = lazy(() => import("./pages/Hierarchy"));
const Contracts = lazy(() => import("./pages/Contracts"));
const Errors = lazy(() => import("./pages/Errors"));
const LifecycleOverview = lazy(() => import("./pages/LifecycleOverview"));
const ReviewInbox = lazy(() => import("./pages/ReviewInbox"));
const CreateContract = lazy(() => import("./pages/CreateContract"));
const EditContract = lazy(() => import("./pages/EditContract"));
const ContractDetails = lazy(() => import("./pages/ContractDetails"));
const ImportContract = lazy(() => import("./pages/ImportContract"));
const InferContract = lazy(() => import("./pages/InferContract"));
const NewVersion = lazy(() => import("./pages/NewVersion"));
const VersionPage = lazy(() => import("./pages/VersionPage"));
const VersionDiff = lazy(() => import("./pages/VersionDiff"));
const Domains = lazy(() => import("./pages/Domains"));
const Systems = lazy(() => import("./pages/Systems"));
const Environments = lazy(() => import("./pages/Environments"));
const Teams = lazy(() => import("./pages/Teams"));
const TeamDetails = lazy(() => import("./pages/TeamDetails"));
const ResetPassword = lazy(() => import("./pages/ResetPassword"));
const Users = lazy(() => import("./pages/Users"));
const UserFeatures = lazy(() => import("./pages/UserFeatures"));
const FeatureFlags = lazy(() => import("./pages/FeatureFlags"));
const ToadieConnections = lazy(() => import("./pages/ToadieConnections"));
const ToadieLinkResolver = lazy(() => import("./pages/ToadieLinkResolver"));
const CreateUser = lazy(() => import("./pages/CreateUser"));
const EditUser = lazy(() => import("./pages/EditUser"));
const ChangePassword = lazy(() => import("./pages/ChangePassword"));
const Changelog = lazy(() => import("./pages/Changelog"));
const NotFound = lazy(() => import("./pages/NotFound"));

function RouteFallback() {
  return (
    <LoadingBlock mih={200} />
  );
}

function Shell() {
  const admin = useAdmin();
  const sections = visibleSections(admin);
  return (
    <TutorialProvider sections={sections}>
      <ShellLayout sections={sections} />
    </TutorialProvider>
  );
}

function ShellLayout({ sections }: { sections: readonly NavSection[] }) {
  const { t } = useTranslation();
  const [opened, { toggle, close }] = useDisclosure();
  const { pathname } = useLocation();
  // Desktop navbar collapse — device-level, persisted like the other view settings; the
  // mobile overlay keeps its own `opened` disclosure above and always shows full labels.
  const [navCollapsed, setNavCollapsed] = useStoredState("appShell.navCollapsed", false, isBoolean);
  const rail = navCollapsed && !opened;

  const activeTo = activeNavPath(
    pathname,
    sections.flatMap((section) => section.items),
  );

  const renderLeaf = (leaf: NavLeaf) => {
    const active = leaf.to === activeTo;
    const Icon = leaf.icon;
    const label = t(leaf.label);
    if (rail) {
      // Icon-only: the accessible NAME stays the label (aria-label), so every locator that
      // finds the link by name works in both modes.
      return (
        <Tooltip key={leaf.to} label={label} position="right" withinPortal>
          <NavLink
            component={RouterLink}
            to={leaf.to}
            active={active}
            aria-current={active ? "page" : undefined}
            aria-label={label}
            leftSection={<Icon size={20} stroke={1.5} />}
            className={classes.railLink}
            onClick={close}
          />
        </Tooltip>
      );
    }
    return (
      <NavLink
        key={leaf.to}
        component={RouterLink}
        to={leaf.to}
        active={active}
        aria-current={active ? "page" : undefined}
        label={label}
        leftSection={<Icon size={18} stroke={1.5} />}
        onClick={close}
      />
    );
  };

  return (
    <AppShell
      header={{ height: 48 }}
      navbar={{ width: { base: 240, sm: rail ? 64 : 216 }, breakpoint: "sm", collapsed: { mobile: !opened } }}
      padding={{ base: "xs", sm: "md" }}
    >
      <AppShell.Header>
        <a href="#main-content" className="skip-link">
          {t("appShell.skipToContent")}
        </a>
        <Box className={classes.appHeaderLayout}>
          <Group gap={8} wrap="nowrap" className={classes.appBrand}>
            <Burger opened={opened} onClick={toggle} hiddenFrom="sm" size="sm"
              data-tour="navigation"
              aria-label={t("appShell.mobileNav")} aria-expanded={opened} aria-controls="app-navigation" />
            {/* Sits beside the Burger, where the nav it toggles lives. */}
            <Tooltip label={t("appShell.toggleNav")} position="right" withinPortal>
              <ActionIcon
                variant="subtle"
                visibleFrom="sm"
                onClick={() => setNavCollapsed(!navCollapsed)}
                aria-label={t("appShell.toggleNav")}
                aria-expanded={!navCollapsed}
                aria-controls="app-navigation"
                data-expanded={!navCollapsed || undefined}
                data-tour={rail ? "navigation" : undefined}
              >
                {navCollapsed ? (
                  <IconLayoutSidebarLeftExpand size={18} />
                ) : (
                  <IconLayoutSidebarLeftCollapse size={18} />
                )}
              </ActionIcon>
            </Tooltip>
            <BrandLogo />
            <Text fw={600} size="md" className={classes.brandText}>
              {t("appShell.brand")}
            </Text>
          </Group>
          <Flex gap={{ base: "xs", sm: "sm" }} align="center" wrap="nowrap">
            <TutorialButton />
            <CommandPalette />
            <NotificationsButton />
            <UserMenu />
          </Flex>
        </Box>
      </AppShell.Header>

      <AppShell.Navbar id="app-navigation" p="xs">
        {/* The link list scrolls when it outgrows the viewport; the version stamp stays pinned. */}
        <AppShell.Section grow component={ScrollArea} type="hover" scrollbarSize={6} offsetScrollbars>
          {sections.map((section, index) => (
            // A labelled, always-open block — never a toggle, so every leaf stays in the DOM
            // for tests and deep links.
            <Box key={section.label} role="group" aria-label={t(section.label)}>
              {rail ? (
                index > 0 && <Divider my={4} mx={8} />
              ) : (
                <Text component="div" className={classes.navSectionLabel} data-tour={index === 0 ? "navigation" : undefined}>
                  {t(section.label)}
                </Text>
              )}
              {section.items.map(renderLeaf)}
            </Box>
          ))}
        </AppShell.Section>
        <AppShell.Section pt="xs" style={{ borderTop: "1px solid var(--mantine-color-default-border)" }}>
          <VersionStamp to="/changelog" ta="center" pt={4} compact={rail} />
        </AppShell.Section>
      </AppShell.Navbar>

      <AppShell.Main id="main-content" tabIndex={-1}>
        {/* A page crash stays inside the main area — header/nav keep working, and navigating
            anywhere remounts the boundary (see components/ErrorBoundary.tsx). The inner
            Suspense keeps the shell mounted while a lazy page chunk loads. */}
        <RouteErrorBoundary>
          <Suspense fallback={<RouteFallback />}>
            <Outlet />
          </Suspense>
        </RouteErrorBoundary>
      </AppShell.Main>
    </AppShell>
  );
}

export default function App() {
  return (
    <Suspense fallback={<RouteFallback />}>
      <Routes>
        <Route path="/login/sso" element={<SsoCallback />} />
        <Route
          path="/login"
          element={
            <RedirectIfAuthed>
              <Login />
            </RedirectIfAuthed>
          }
        />
        <Route
          path="/reset-password"
          element={
            <RedirectIfAuthed>
              <ResetPassword />
            </RedirectIfAuthed>
          }
        />
        <Route element={<RequireAuth />}>
          <Route element={<Shell />}>
            <Route index element={<Hierarchy />} />
            <Route path="contracts" element={<Contracts />} />
            <Route path="errors" element={<Errors />} />
            <Route path="lifecycle" element={<LifecycleOverview />} />
            <Route path="reviews" element={<ReviewInbox />} />
            <Route path="contracts/new" element={<CreateContract />} />
            <Route path="contracts/import" element={<ImportContract />} />
            {/* Literal segments — registered above the "contracts/:id" family so they win the match. */}
            <Route path="contracts/infer" element={<InferContract />} />
            <Route path="contracts/:id" element={<ContractDetails />} />
            <Route path="contracts/:id/edit" element={<EditContract />} />
            <Route path="contracts/:id/diff" element={<VersionDiff />} />
            <Route path="contracts/:id/infer" element={<InferContract />} />
            <Route path="contracts/:id/versions/new" element={<NewVersion />} />
            <Route path="contracts/:id/versions/:vid" element={<VersionPage />} />
            <Route path="domains" element={<Domains />} />
            <Route path="systems" element={<Systems />} />
            <Route path="environments" element={<Environments />} />
            {/*
              The way IN from Toadie. This path is a PUBLIC, STABLE cross-app contract: Toadie
              hard-codes it in a calculated blueprint property (`"<covenant>/toadie/api/" +
              (.identifier | @uri)`), so renaming it breaks every entity page over there.
              Covenant never builds this URL itself — see `.claude/docs/toadie-integration.md`.
            */}
            <Route path="toadie/:blueprint/:identifier" element={<ToadieLinkResolver />} />
            <Route path="teams" element={<Teams />} />
            <Route path="teams/:id" element={<TeamDetails />} />
            {/* The management surface — ADMIN only, guarded once here (the pages no longer redirect themselves). */}
            <Route element={<RequireAdmin />}>
              <Route path="users" element={<Users />} />
              <Route path="users/new" element={<CreateUser />} />
              <Route path="users/:id/edit" element={<EditUser />} />
              <Route path="users/:id/features" element={<UserFeatures />} />
              <Route path="feature-flags" element={<FeatureFlags />} />
              <Route path="toadie-connections" element={<ToadieConnections />} />
            </Route>
            <Route path="change-password" element={<ChangePassword />} />
            <Route path="changelog" element={<Changelog />} />
            {/* The authenticated catch-all — LAST child, never feature-gated. */}
            <Route path="*" element={<NotFound />} />
          </Route>
        </Route>
      </Routes>
    </Suspense>
  );
}
