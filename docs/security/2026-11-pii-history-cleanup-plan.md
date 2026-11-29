# Plan: remove hard-coded personal data from public history and artifacts

**Status: PLAN ONLY.** No history has been rewritten and nothing has been force-pushed. Every step marked 🔒 needs the repository owner's explicit approval at the time it runs.

This document deliberately contains **none of the personal values**. It refers to them as "the four values": the service provider's name, national ID number, address, and a Latin transliteration of the name.

## What is exposed (measured 2026-11-29)

| Location | Exposed? | Public? | Notes |
|---|---|---|---|
| Git history on GitHub | **Yes.** Introduced in one commit on 2026-08-27, in `agreement-document.component.ts` (3 values) and `.html` (2 values) | **Yes, the repository is public** | 0 forks. 58 commits on `main` since then, 19 merged PRs and 11 open PRs on top of that history, 39 remote branches, no tags. |
| Cloudflare Pages: production (`backoffice-cug.pages.dev`) | **Yes, all four values in the JS bundle** | **Yes**, HTTP 200 with no login | |
| Cloudflare Pages: every preview and per-commit deployment (for example `<hash>.backoffice-cug.pages.dev`, `<branch>.backoffice-cug.pages.dev`) | **Yes** (two current previews checked; every past deployment is a separate live URL) | **Yes** | Pages keeps every deployment reachable until it is deleted. |
| Production site (EC2) | **Yes, all four values in the JS bundle** | **Yes.** The bundle loads before login. | The TLS certificate also expired on 2026-11-17. |
| GitHub Actions artifacts (17 `.dockerbuild` records) | **No.** 136 extracted files scanned for all four values. | Downloadable by any signed-in GitHub user | |
| ECR images (`backoffice-frontend`) | Very likely, since they contain the same bundle | No, the registry is private | |
| Search engines and web archives | **Unknown**, not checked | | |

## Order of operations

The order matters: stop *new* exposure first, then remove existing copies, and rewrite history last.

### Step 1: stop serving the values (no history change)

1. Set the real values **only in server config**:
   - Add four SSM parameters (`/backoffice/service_provider_{name,id_number,address,signature_name}`, `SecureString` for the ID number).
   - Have `/home/ec2-user/app/fetch-env.sh` write them to `.env` as `SERVICE_PROVIDER_NAME`, `SERVICE_PROVIDER_ID_NUMBER`, `SERVICE_PROVIDER_ADDRESS` and `SERVICE_PROVIDER_SIGNATURE_NAME`.
   - Confirm the compose file passes `.env` to the `backend` container.
2. 🔒 Merge the security-fix PR. It removes the values from the code; the bundle then contains only placeholders, and the real values reach only the logged-in coach and holders of a signing-link token, through the API.
3. Verify: re-run the exposure scan (bundle scan by count only) against production and `backoffice-cug.pages.dev`. Both should report "absent".
4. Renew the expired TLS certificate. That isn't part of this cleanup, but it's a live production problem.

### Step 2: remove deployed copies (no history change)

1. 🔒 **Cloudflare Pages:** delete **all** deployments older than the fix, in the dashboard (Pages → `backoffice` → Deployments) or through the API. Each one is a public URL holding the old bundle.
2. 🔒 **Decide whether Cloudflare Pages is needed at all.** Production runs on EC2, and Pages publishes a public copy of every branch, including unmerged work. If it's kept, put previews behind Cloudflare Access. If not, disconnect the integration.
3. 🔒 **Optional:** delete old `backoffice-frontend` images in ECR. They're private, so this is lower priority.

### Step 3: rewrite Git history 🔒 (needs separate, explicit approval)

Rewriting history doesn't make leaked data secret again: anyone may already have cloned the repository or a page may have been cached. It does stop the repository from serving the values going forward. Plan it for a time when nothing else is in flight.

**Prepare:**

1. 🔒 **Strongly consider making the repository private first.** It's instant, reversible, and stops exposure while the rest is done. Note that the Cloudflare Pages build and the CI workflows keep working for private repositories.
2. Finish, merge or close the open PRs (#37, #39–#48). Each one's commits are based on the old history and will need rebasing afterwards. Expect to recreate PR #48 (multi-tenancy) from a rebased branch.
3. Take a full mirror backup (`git clone --mirror`). Keep it on an encrypted disk only, and delete it after the rewrite is verified. It contains the values.
4. Write the four values into a local `replacements.txt` (`value==>[REDACTED]`) **outside the repository**. Never commit it, and delete it afterwards.

**Rewrite (in a fresh mirror clone):**

```bash
git clone --mirror git@github.com:Yakirsolo/backoffice.git backoffice-rewrite.git
cd backoffice-rewrite.git
git filter-repo --replace-text ../replacements.txt        # all branches; also rewrites commit messages if they contain a value
# verify: for each value, `git log --all -S"<value>"` must print nothing
```

**Push, with these safeguards:**

1. 🔒 The `protect-main` ruleset blocks force-pushes (`non_fast_forward`). Temporarily disable that rule for the push, then **re-enable it immediately afterwards and confirm it's active.**
2. 🔒 **Disable `deploy.yml` (Actions → Disable workflow) before pushing.** Every push to `main`, force-pushes included, triggers a production deploy. Re-enable it afterwards.
3. 🔒 `git push --force --mirror` from the rewritten mirror.
4. Re-enable the ruleset and the deploy workflow.

**After the push:**

1. 🔒 **GitHub Support:** open a request to purge cached views and unreferenced commits, and to clear the **pull request refs** (`refs/pull/*`). Those are read-only and still point at the old commits, so a force-push can't remove them. Without this, the old commits stay reachable through PR pages. GitHub documents this under "Removing sensitive data from a repository".
2. Everyone with a clone, including this machine, deletes it and re-clones. An old clone must never be pushed, because it would re-introduce the values.
3. Rebase or recreate the open PRs on the new history.
4. Verify on GitHub: code search, and spot-checking the old commit URL, should no longer show the values once Support confirms.

### Step 4: outside GitHub

- Check search engines and the Wayback Machine for the Pages and production URLs, and request removal if they're cached.
- **The data subject:** the four values identify a real person. Tell them what was exposed, where and for how long (since 2026-08-27). Take legal advice on whether the Israeli Privacy Protection Law creates a reporting obligation for an exposed national ID number.

## Not covered here

- **The local development database**, which appears to contain real client data. It's a separate issue to review.
- **Production database backups**, which are covered by the multi-tenancy runbook.
