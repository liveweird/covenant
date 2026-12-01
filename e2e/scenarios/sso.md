# Okta single sign-on

- **Spec**: [tests/sso.spec.ts](../tests/sso.spec.ts)
- **Actors**: an administrator, a regular user and an unknown identity at the stub provider
- **Owns** (exclusive server-side state): one throwaway regular user and the test browser sessions

The browser uses the isolated SSO Compose project with its stub OpenID Connect provider.
Automatic provisioning is disabled.

## Scenario: Okta links an approved user, restores the requested page and signs out at the provider

1. As an administrator, create a regular user with a password and approve its email for SSO.
2. Open Contracts without a session and choose **Sign in with Okta**.
3. Enter the approved email with a different name at the provider.
4. Verify that Contracts opens, the same user is linked, and its name and password are preserved.
5. Sign out from the account menu and verify that the browser visits the provider's end-session page and returns to Covenant.
6. Choose Okta again and verify that it asks for an identity. Verify password sign-in still works, then delete the test account.

## Scenario: Okta declines an unknown account when automatic provisioning is disabled

1. Choose **Sign in with Okta** and enter a fresh email at the provider.
2. Verify that Covenant returns to the sign-in page with an account eligibility message and the password form.
