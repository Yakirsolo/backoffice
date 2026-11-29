# Runbook: configure the agreement's service-provider details (PR #49)

PR #49 removes the coach's personal details from the code. The backend now reads them from four environment variables and serves them to the agreement generator (logged-in coach) and the public signing page (token holders). **Complete every step here before merging PR #49.** Otherwise agreements will show placeholders (`[שם נותנת השירות]`, `[ת.ז]`, `[כתובת]`) instead of the coach's details.

> **Never** paste the real values into a terminal command, a commit, a ticket, a chat, or a log. Every check below prints **lengths or yes/no only**.

## How a value travels (verified 2026-11-30, read-only)

```
SSM Parameter Store (/backoffice/service_provider_*, SecureString, aws/ssm key)
  → fetch-env.sh on the instance (get_param = aws ssm get-parameter --with-decryption)
  → /home/ec2-user/app/.env (mode 600, owned by ec2-user)
  → docker-compose.yml: the backend service's explicit `environment:` list   ← must be added (step 3)
  → backend container env → application.yml app.service-provider.* → API
```

Facts this relies on:

- **IAM: no change needed.** The instance role `backoffice-ec2-ssm-role` already allows `ssm:GetParameter` and `ssm:GetParameters` on `parameter/backoffice/*`, and `kms:Decrypt` on the key behind `alias/aws/ssm`. The existing secrets use that same key.
- **The compose file needs editing.** The backend service in `docker-compose.yml` lists its variables explicitly and doesn't load `.env` wholesale, so **adding them to `.env` alone isn't enough.**
- **Every deploy runs `fetch-env.sh`** and then `docker compose pull && up -d`. The merge of PR #49 therefore picks up the new values automatically, provided steps 1 to 3 are done.

## Step 1: create the SSM parameters (you, from a machine with AWS admin access)

| Parameter name | Type | KMS key | Holds | Backend variable |
|---|---|---|---|---|
| `/backoffice/service_provider_name` | SecureString | `alias/aws/ssm` (default) | the name as it should appear on agreements | `SERVICE_PROVIDER_NAME` |
| `/backoffice/service_provider_id_number` | SecureString | `alias/aws/ssm` | the national ID number | `SERVICE_PROVIDER_ID_NUMBER` |
| `/backoffice/service_provider_address` | SecureString | `alias/aws/ssm` | the address, without a leading "מ" (the template adds it) | `SERVICE_PROVIDER_ADDRESS` |
| `/backoffice/service_provider_signature_name` | SecureString | `alias/aws/ssm` | the Latin-letter name shown in the cursive signature line (optional; the name is used if this is empty) | `SERVICE_PROVIDER_SIGNATURE_NAME` |

All four are personal data, so all four are `SecureString`, Standard tier, no expiry.

**Preferred: the AWS Console**, which leaves no shell history. Go to Systems Manager → Parameter Store → Create parameter. Enter the name from the table, Tier = Standard, Type = SecureString, KMS key source = My current account, key `alias/aws/ssm`. Paste the value with no leading or trailing spaces.

**Or with the CLI.** The value is read without echo and never appears on the command line or in history:

```bash
for p in name id_number address signature_name; do
  printf 'value for service_provider_%s: ' "$p"; IFS= read -rs V; echo
  aws ssm put-parameter --region il-central-1 --name "/backoffice/service_provider_$p" \
    --type SecureString --key-id alias/aws/ssm --value "$V" --no-overwrite > /dev/null && echo "  created"
  unset V
done
```

**Check (prints lengths only):**

```bash
for p in name id_number address signature_name; do
  printf '%-16s ' "$p"; aws ssm get-parameter --region il-central-1 --name "/backoffice/service_provider_$p" \
    --with-decryption --query 'length(Parameter.Value)' --output text
done
```

- [ ] All four exist and have a plausible length (an ID number is 9). Write the four lengths down for steps 4 and 6.

## Step 2: add the four lines to `fetch-env.sh` (on the instance)

**Do step 1 first.** If a parameter is missing, the `$(get_param …)` inside the heredoc can write an **empty** value instead of stopping the script.

Back up the script, then add these four lines inside the `cat > "$APP_DIR/.env" <<EOF … EOF` block, next to the existing `get_param` lines:

```bash
sudo -u ec2-user cp /home/ec2-user/app/fetch-env.sh /home/ec2-user/app/fetch-env.sh.bak-$(date +%F)
```

```
SERVICE_PROVIDER_NAME=$(get_param /backoffice/service_provider_name)
SERVICE_PROVIDER_ID_NUMBER=$(get_param /backoffice/service_provider_id_number)
SERVICE_PROVIDER_ADDRESS=$(get_param /backoffice/service_provider_address)
SERVICE_PROVIDER_SIGNATURE_NAME=$(get_param /backoffice/service_provider_signature_name)
```

Leave them **unquoted**, like the existing lines. Compose reads an unquoted `.env` value literally, so a Hebrew address containing an apostrophe (`רח'`) is safe. Quoting it in single quotes would break exactly that case.

## Step 3: add the four variables to the backend in `docker-compose.yml` (on the instance)

Back up `docker-compose.yml` the same way. Under `services.backend.environment`, keep the existing indentation and add:

```yaml
      SERVICE_PROVIDER_NAME: ${SERVICE_PROVIDER_NAME}
      SERVICE_PROVIDER_ID_NUMBER: ${SERVICE_PROVIDER_ID_NUMBER}
      SERVICE_PROVIDER_ADDRESS: ${SERVICE_PROVIDER_ADDRESS}
      SERVICE_PROVIDER_SIGNATURE_NAME: ${SERVICE_PROVIDER_SIGNATURE_NAME}
```

The current backend (`main`) ignores these variables, so **steps 2 and 3 change nothing for the running app.** Don't run `docker compose up` now; the PR #49 deploy applies them.

## Step 4: verify the configuration before merging (prints lengths and key names only)

```bash
cd /home/ec2-user/app && export LC_ALL=C.UTF-8        # count characters, not bytes (Hebrew)
sudo -u ec2-user ./fetch-env.sh                                    # regenerates .env (same as every deploy)
for k in NAME ID_NUMBER ADDRESS SIGNATURE_NAME; do                 # lengths in .env must equal the step 1 lengths
  printf '%-16s ' $k; sudo grep "^SERVICE_PROVIDER_$k=" .env | cut -d= -f2- | tr -d '\n' | wc -m
done
sudo docker compose config --format json | jq -r '.services.backend.environment | to_entries[]
  | select(.key|startswith("SERVICE_PROVIDER_")) | "\(.key) length=\(.value|length)"'   # what the container WILL get
sudo docker compose config --quiet && echo "compose file valid"
```

- [ ] **PASS** only if all four variables appear in the compose output, each length equals the SSM length from step 1, and the compose file is valid. Anything else is **FAIL**: fix it before merging.

> `wc -m` under `LC_ALL=C.UTF-8` and jq's `length` both count characters, so Hebrew values compare correctly. Verified on the instance: `jq` is installed, Docker Compose is v5.4.0 (supports `config --format json`), and the `C.UTF-8` locale is available.

## Step 5: merge PR #49 (only with the owner's approval)

The merge deploys automatically. `fetch-env.sh` runs first, then the backend container is recreated with the new image and the new variables.

## Step 6: verify production after the deploy

1. **The container got the values** (lengths only; they must equal step 1):
   ```bash
   cd /home/ec2-user/app && export LC_ALL=C.UTF-8
   for k in NAME ID_NUMBER ADDRESS SIGNATURE_NAME; do
     printf '%-16s ' $k; sudo docker compose exec -T backend sh -c "printenv SERVICE_PROVIDER_$k | tr -d '\n' | wc -m"
   done
   ```
2. **The API serves them.** Log in as the coach, then go to הסכמים → צור הסכם. The preview must show the coach's name, ID number, address and cursive signature, **not** the bracketed placeholders. The public signing page reads the same server configuration; that's covered by `ServiceProviderApiTest.publicSigningViewCarriesProviderDetails`.
3. **The public bundle is clean.** Re-run the exposure check (presence or absence only) against `https://backoffice-nutrition.duckdns.org`. All four values must be **absent**.

## Changing or rolling back

- **Wrong value:** update the SSM parameter (`--overwrite`), then run `sudo -u ec2-user ./fetch-env.sh && sudo docker compose up -d backend` (about 20 s backend restart), then repeat step 6.
- **Undo steps 2 and 3:** restore the `.bak-<date>` files. With PR #49 deployed, agreements then fall back to placeholders. That's safe: no personal data in the bundle, only missing details.
