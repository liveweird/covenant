# Guided tutorials

- **Spec**: [tests/tutorials.spec.ts](../tests/tutorials.spec.ts)
- **Actors**: the seed administrator (`admin@covenant.local`)
- **Owns** (exclusive server-side state): nothing — read-only

## Scenario: tutorials explain every navigation section without changing workspace data

1. The admin signs in, narrows the browser to phone width, and opens **Tutorials** from the
   account menu.
   - *Expected*: Help, Search, Notifications, and the account menu fit in that order at 320 px. The accessible
     **Tutorials** dialog lists the quick app tour and guides grouped under **Catalog**,
     **Registries**, and **Administration**. Representative guides from every group are visible.
2. They start **Quick app tour** and move forward, back, and then through **Done**.
   - *Expected*: the four-step overview exposes explicit navigation controls, can revisit its
     first step, closes on completion, and keeps the route where the overview began.
3. At desktop width they use the question mark immediately left of Search, labelled **How this
   page works**, on the Hierarchy landing page.
   - *Expected*: Help, Search, and Notifications sit together on the right. The guide spotlights
     the page heading. Escape closes it and returns focus to the launcher.
4. They replay the Hierarchy guide and complete it.
   - *Expected*: the guide contains a localized visual aid, completes through **Done**, and
     returns focus to the same header icon.
5. They navigate to Changelog and use the question mark again.
   - *Expected*: because Changelog is outside the left-side menu, the icon is labelled
     **Tutorials**, opens the full library, and regains focus when it closes.
6. They reopen the library from Changelog and select **Contracts**.
   - *Expected*: the app opens Contracts and starts its illustrated guide. The Next control
     receives focus. Browser Back closes the guide, returns to Changelog, and restores focus
     to the header icon.
7. They open the Toadie connections guide in Polish and dark mode at a short phone viewport.
   - *Expected*: the localized visual aid and walkthrough controls fit inside the viewport.
     The user exits by pressing the labelled close button.
8. The journey observes API traffic after sign-in.
   - *Expected*: tutorials send no non-GET API requests other than a possible silent session
     refresh.

## Not covered here (and why)

- **Every guide's complete prose and every diagram** — locale parity and the focused tutorial
  definition/component tests pin the complete bilingual catalogue. This black-box journey samples
  one representative contextual guide and all library groups.
- **Regular-user administration gating** — authorization and navigation unit tests pin the same
  shared role filter used by the tutorial library, without creating an account for a read-only
  walkthrough.
