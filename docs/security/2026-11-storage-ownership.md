# Storage (S3) ownership checks: multi-tenancy phase 1

**Verification status: application-level only.** Every check below is in the backend code and covered by unit or MockMvc tests with `StorageService`'s S3 calls mocked. **No test ran against a real S3 bucket.** Storage isn't configured locally, and the rehearsal skipped file endpoints (503). S3-level isolation is **not verified**, and it isn't claimed. The post-deploy upload and download check in the runbook (step 5) is the first real-S3 exercise.

## The one fact everything rests on

S3 itself provides **no per-tenant isolation**. There is one bucket and one IAM user (`backoffice-app-storage`), with `PutObject`, `GetObject` and `DeleteObject` on **every** object in the bucket. Tenant separation in storage exists only because the backend decides which keys it will presign, store or delete. The browser never gets AWS credentials, only presigned URLs for specific keys.

## Key layout

| Object | Key (new uploads) | Built where |
|---|---|---|
| Customer photo / document / signed agreement | `tenants/{tenantId}/customers/{customerId}/{photos\|documents\|agreements}/{random-uuid}-{sanitised-name}` | `StorageService.buildKey(customerId, …)` |
| Expense receipt | `tenants/{tenantId}/expenses/receipts/{random-uuid}-{name}` | `StorageService.buildKey("expenses/receipts", …)` |
| Agreement signed before being linked to a customer | `tenants/{tenantId}/leads/{signatureRequestId}/agreements/{random-uuid}-signed-agreement.pdf` | `SignatureRequestService.createUploadUrl` |

`tenantId` always comes from `TenantContext.requireTenant()`. That's the logged-in user's tenant, or the signing link's tenant on public signing. It never comes from the request. `requireTenant()` throws if there is no tenant or the scope is root, so a key can't be built outside a real tenant. Existing (pre-V12) objects keep their old keys (`customers/…`, `expenses/receipts/…`). They're stored on their rows and stay valid, and no objects were moved.

## Per operation

| Operation | Endpoint(s) | Ownership checks | Test coverage |
|---|---|---|---|
| **Issue upload URL** (presigned PUT, 10 min) | `POST /customers/{id}/photos/upload-url`, `POST /customers/{id}/documents/upload-url` | (1) `CustomerOwnershipInterceptor`: the customer must be the caller's, otherwise 404. (2) The key is built server-side with the caller's tenant and the customer id, plus a random UUID. (3) Documents only: content type allow-list and a 20 MB declared size limit. | `TenantIsolationApiTest.everyChildCreateOrUploadUnderAnotherTenantsCustomerIsNotFound`, `StorageServiceKeyTest` |
| | `POST /expenses/upload-url` | Key built with the caller's tenant; receipt content-type allow-list. | `StorageServiceKeyTest.businessKeyIsTenantPrefixed` |
| | `POST /public/sign/{token}/upload-url` (no login) | The tenant is resolved from the token hash (`SigningTenantLookup`). The key is built in that tenant and **stored on the signature request**, so completion never trusts a client key. | `PublicSigningTenancyTest` |
| **Confirm upload** (store a client-supplied key on a row) | `POST /customers/{id}/photos`, `POST /customers/{id}/documents` | Interceptor (customer must be the caller's), plus `requireOwnedCustomerKey`: the key must start with `tenants/{callerTenant}/customers/{thatCustomer}/`, otherwise 400. Photos only: a linked measurement must belong to the same customer. | `TenantIsolationApiTest.anotherTenantsStorageKeyIsRejected`, `…photoCannotBeLinked…`, `StorageServiceKeyTest` |
| | `POST`/`PATCH /expenses` with `receiptStorageKey` | A new key must start with `tenants/{callerTenant}/expenses/receipts/`. Re-sending the key already stored on that expense is allowed, which keeps legacy keys editable. | `TenantIsolationApiTest.anotherTenantsStorageKeyIsRejected`, `…existingLegacyReceiptKeyCanBeResentOnUpdate` |
| | `POST /public/sign/{token}/complete` | Uses the **server-stored** key; `HEAD` confirms the object exists and reads its real size. | `PublicSigningTenancyTest.completeWritesInSignersTenant` (HEAD mocked) |
| **Issue download URL** (presigned GET, 10 min) | photo and document lists, document confirm response, expense list, unlinked agreements | Keys are read **only from rows** returned by tenant-filtered queries (`@TenantId`). A request never supplies a key to presign. | `TenantIsolationApiTest.listsContainOnlyOwnRows` |
| **Delete object** | `DELETE /customers/{id}/photos/{pid}`, `DELETE /customers/{id}/documents/{did}`, expense receipt replace/remove/delete, `DELETE /agreements/unlinked/{id}` | The row is loaded by tenant-filtered lookup and must match the customer in the path; the key comes from that row. Receipts: only keys under a receipts prefix (legacy or tenant) are ever deleted. | `TenantIsolationApiTest.mixedIdsAreNotFound`, `…otherTenantsTopLevelRowsAreNotFound` |

## What is NOT protected (known limitations)

1. **Presigned URLs are bearer capabilities.** Anyone holding a URL can use it until it expires (10 minutes, `app.storage.presign-minutes`). That's inherent to presigning, and nothing ties a URL to a user or tenant once issued.
2. **The presigned PUT doesn't bind size.** The document size limit is checked on the *declared* `sizeBytes`, but the URL itself doesn't enforce `Content-Length`. A client could upload a larger object to its own issued key. Photo upload URLs have no content-type or size check at all. This predates this branch and isn't a cross-tenant issue.
3. **Photo and document confirm don't verify the object exists.** Only the signing flow does a `HEAD`. A row can point at a key that was never uploaded, inside the caller's own prefix. This predates this branch.
4. **No bucket-level enforcement.** A bug that presigns an attacker-chosen key, or a leaked app key, reaches every tenant's objects. Mitigations for later: per-prefix IAM conditions are impractical with one app user, but S3 server access logging or CloudTrail data events would at least make object access auditable. Neither is enabled today (see `CLAUDE.md`, "Known gaps").
5. **Legacy keys aren't tenant-prefixed.** Pre-V12 objects stay at `customers/…` and `expenses/receipts/…`. They're only reachable through tenant #1's rows, but a tenant-prefix audit of the bucket wouldn't cover them.
6. **Deleting a customer doesn't delete their objects.** `DELETE /customers/{id}` cascades the rows but leaves the customer's photos and documents in S3 as orphans. This predates this branch. They become unreachable through the app, because no row points at them, but they aren't erased.
7. **Not verified against real S3**, as stated at the top.
