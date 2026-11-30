# Cloudflare Pages: deployments that contain the exposed personal data

**Status: deletion list only. Nothing has been deleted.** Delete only after PR #49 is merged, production is verified clean (the bundle scan reports "absent"), and the agreements show the configured details (see `docs/runbooks/2026-11-service-provider-config.md`, step 6).

The values themselves are deliberately not in this file.

## How this list was built (2026-11-30)

- **Source:** for every commit reachable from the current remote branches since 2026-08-27, the Cloudflare Pages check run's deployment URL. Each commit's agreement template was checked for the values.
- **Result: 53 deployments found, 51 EXPOSED, 2 clean.** The clean ones are PR #49's own builds.
- **Not covered:** deployments of commits that are no longer on any branch, and the per-branch alias URLs (`<branch>.backoffice-cug.pages.dev`). **The authoritative list is Cloudflare's own** (below).

## Rule

- **Delete** every deployment whose commit contains the values. That means every deployment built before the PR #49 merge, on any branch, except PR #49's previews.
- **Keep** the first production deployment built after the PR #49 merge, and PR #49's previews (clean). Later clean builds are fine too.
- **Branch previews:** until PR #49 is merged, every new push of a branch based on the old `main` (for example PR #48 or `docs/tls-renewal-automation`) creates **another** exposed preview. Either avoid such pushes, or set Pages → Settings → Builds → *Preview branch control* to `None` until the merge.

## Authoritative list and deletion (Cloudflare API; needs a token with *Cloudflare Pages: Edit*)

```bash
ACC=<cloudflare account id>; PROJ=backoffice; T=<api token>   # don't paste the token into shared logs
KEEP='f8a26df 65ffa2e <post-merge production commit>'            # short commit hashes to keep
for page in 1 2 3 4 5 6; do
  curl -s -H "Authorization: Bearer $T" "https://api.cloudflare.com/client/v4/accounts/$ACC/pages/projects/$PROJ/deployments?per_page=25&page=$page" \
   | jq -r '.result[] | [.id, .url, (.deployment_trigger.metadata.commit_hash // "")[0:7], .deployment_trigger.metadata.branch, .environment, .created_on[0:10]] | @tsv'
done > deployments.tsv
awk -F'\t' -v keep="$KEEP" 'BEGIN{n=split(keep,k," "); for(i=1;i<=n;i++) K[k[i]]=1} !($3 in K)' deployments.tsv > to-delete.tsv
wc -l deployments.tsv to-delete.tsv        # review to-delete.tsv by hand before the next step
while IFS=$'\t' read -r id url sha br env d; do
  curl -s -X DELETE -H "Authorization: Bearer $T" "https://api.cloudflare.com/client/v4/accounts/$ACC/pages/projects/$PROJ/deployments/$id?force=true" | jq -r --arg u "$url" '"\(.success)  \($u)"'
done < to-delete.tsv
```

- `?force=true` is needed for deployments that a branch alias still points to. Cloudflare refuses to delete the **active production** deployment; that's why the post-merge (clean) production build must exist first.
- **Afterwards,** re-run the bundle scan (presence or absence only) against `backoffice-cug.pages.dev` and a few of the deleted URLs. Deleted ones should no longer serve the old bundle.

## Known deployments (from GitHub check runs)

| # | URL | Commit | Date | Contains data |
|---|---|---|---|---|
| 1 | https://3ff2e9aa.backoffice-cug.pages.dev | `027d495` | 2026-08-30 | **yes, delete** |
| 2 | https://5bc24067.backoffice-cug.pages.dev | `75377bf` | 2026-08-30 | **yes, delete** |
| 3 | https://33d3958a.backoffice-cug.pages.dev | `a618b7d` | 2026-08-30 | **yes, delete** |
| 4 | https://042a66d6.backoffice-cug.pages.dev | `dd04926` | 2026-08-30 | **yes, delete** |
| 5 | https://b3e4d4ea.backoffice-cug.pages.dev | `07780a3` | 2026-08-30 | **yes, delete** |
| 6 | https://93fe7191.backoffice-cug.pages.dev | `c41d5a6` | 2026-08-30 | **yes, delete** |
| 7 | https://ad5c44c6.backoffice-cug.pages.dev | `8b699d6` | 2026-08-30 | **yes, delete** |
| 8 | https://9275dc7c.backoffice-cug.pages.dev | `6d3152d` | 2026-09-07 | **yes, delete** |
| 9 | https://ee6c530a.backoffice-cug.pages.dev | `f041f4b` | 2026-09-07 | **yes, delete** |
| 10 | https://2e734c91.backoffice-cug.pages.dev | `11ce864` | 2026-09-07 | **yes, delete** |
| 11 | https://923bdcb0.backoffice-cug.pages.dev | `6fd6e04` | 2026-09-07 | **yes, delete** |
| 12 | https://62a9463e.backoffice-cug.pages.dev | `0cac053` | 2026-09-13 | **yes, delete** |
| 13 | https://9d4d686e.backoffice-cug.pages.dev | `0ccaeef` | 2026-09-13 | **yes, delete** |
| 14 | https://40ca59fa.backoffice-cug.pages.dev | `9294b12` | 2026-09-13 | **yes, delete** |
| 15 | https://c01809f0.backoffice-cug.pages.dev | `366c48b` | 2026-09-13 | **yes, delete** |
| 16 | https://d206cc48.backoffice-cug.pages.dev | `85e0479` | 2026-09-13 | **yes, delete** |
| 17 | https://1a057b6c.backoffice-cug.pages.dev | `1331600` | 2026-09-13 | **yes, delete** |
| 18 | https://fbd52916.backoffice-cug.pages.dev | `6d493c3` | 2026-09-13 | **yes, delete** |
| 19 | https://59f59f8f.backoffice-cug.pages.dev | `4986daa` | 2026-09-15 | **yes, delete** |
| 20 | https://296c77aa.backoffice-cug.pages.dev | `3c1c869` | 2026-09-15 | **yes, delete** |
| 21 | https://65c243e2.backoffice-cug.pages.dev | `6a935fa` | 2026-09-15 | **yes, delete** |
| 22 | https://be1c9850.backoffice-cug.pages.dev | `7a0c74d` | 2026-09-15 | **yes, delete** |
| 23 | https://6979af5e.backoffice-cug.pages.dev | `4ed94f7` | 2026-09-23 | **yes, delete** |
| 24 | https://783b6dc2.backoffice-cug.pages.dev | `44c9c49` | 2026-09-23 | **yes, delete** |
| 25 | https://3c8d6529.backoffice-cug.pages.dev | `c8f13f2` | 2026-09-27 | **yes, delete** |
| 26 | https://2cf996d3.backoffice-cug.pages.dev | `6d2bec9` | 2026-09-27 | **yes, delete** |
| 27 | https://ba53f3fb.backoffice-cug.pages.dev | `41fd6b0` | 2026-09-27 | **yes, delete** |
| 28 | https://66d35358.backoffice-cug.pages.dev | `1d984db` | 2026-09-28 | **yes, delete** |
| 29 | https://9fba08ab.backoffice-cug.pages.dev | `cf46f2d` | 2026-09-28 | **yes, delete** |
| 30 | https://5689663e.backoffice-cug.pages.dev | `cd2c144` | 2026-09-29 | **yes, delete** |
| 31 | https://5658f266.backoffice-cug.pages.dev | `76642cd` | 2026-09-29 | **yes, delete** |
| 32 | https://275d965b.backoffice-cug.pages.dev | `fe85b54` | 2026-10-15 | **yes, delete** |
| 33 | https://513571f8.backoffice-cug.pages.dev | `e2ae7ec` | 2026-10-15 | **yes, delete** |
| 34 | https://de70cccb.backoffice-cug.pages.dev | `c42cb79` | 2026-11-21 | **yes, delete** |
| 35 | https://0fe6b664.backoffice-cug.pages.dev | `98e2055` | 2026-11-21 | **yes, delete** |
| 36 | https://5dab56eb.backoffice-cug.pages.dev | `5cbb4b0` | 2026-11-21 | **yes, delete** |
| 37 | https://00d9d200.backoffice-cug.pages.dev | `db1df6d` | 2026-11-21 | **yes, delete** |
| 38 | https://9f9a8420.backoffice-cug.pages.dev | `ad25b51` | 2026-11-21 | **yes, delete** |
| 39 | https://0472210f.backoffice-cug.pages.dev | `573b4f6` | 2026-11-21 | **yes, delete** |
| 40 | https://a2142bf8.backoffice-cug.pages.dev | `cb9a5ad` | 2026-11-25 | **yes, delete** |
| 41 | https://3125d533.backoffice-cug.pages.dev | `8916f53` | 2026-11-25 | **yes, delete** |
| 42 | https://428c76db.backoffice-cug.pages.dev | `a64e0d3` | 2026-11-25 | **yes, delete** |
| 43 | https://bf45b816.backoffice-cug.pages.dev | `3a15a64` | 2026-11-25 | **yes, delete** |
| 44 | https://5a1c3191.backoffice-cug.pages.dev | `51ff1f3` | 2026-11-25 | **yes, delete** |
| 45 | https://24791e80.backoffice-cug.pages.dev | `ba52223` | 2026-11-25 | **yes, delete** |
| 46 | https://2ebc5b46.backoffice-cug.pages.dev | `b9bdcaf` | 2026-11-25 | **yes, delete** |
| 47 | https://54568aa5.backoffice-cug.pages.dev | `884d962` | 2026-11-25 | **yes, delete** |
| 48 | https://0e92a883.backoffice-cug.pages.dev | `098ce58` | 2026-11-25 | **yes, delete** |
| 49 | https://542d88c3.backoffice-cug.pages.dev | `5236e1b` | 2026-11-29 | **yes, delete** |
| 50 | https://b72d9dad.backoffice-cug.pages.dev | `9ef41af` | 2026-11-30 | **yes, delete** |
| 51 | https://d9473439.backoffice-cug.pages.dev | `c261c92` | 2026-11-30 | **yes, delete** |
| – | https://c4db92a4.backoffice-cug.pages.dev | `f8a26df` | 2026-11-30 | no, keep (PR #49) |
| – | https://e95c8e8a.backoffice-cug.pages.dev | `65ffa2e` | 2026-11-29 | no, keep (PR #49) |
| – | `backoffice-cug.pages.dev` (production alias) | latest `main` | – | **yes until PR #49 is merged** |
