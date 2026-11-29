# Runbook: TLS certificate renewal (Let's Encrypt, webroot)

**Status:** the certificate was renewed manually on 2026-11-29 after it expired on 2026-11-17. The current certificate expires on **2027-02-27**. The automation below is **proposed and not installed**.

## How TLS works here (verified 2026-11-29/30)

- **Who terminates TLS:** the `frontend` container's nginx terminates TLS for `backoffice-nutrition.duckdns.org`. DNS is DuckDNS pointing straight at the Elastic IP. **Cloudflare isn't in this path**; it only hosts the separate Pages copy.
- **The certificate:** a 90-day Let's Encrypt certificate stored on the host in `/etc/letsencrypt`, mounted **read-only** into `frontend` at the same path. nginx reads `/etc/letsencrypt/live/backoffice-nutrition.duckdns.org/{fullchain,privkey}.pem`.
- **How the challenge is answered:** nginx answers ACME HTTP-01 challenges on port 80 at `location /.well-known/acme-challenge/ { root /var/www/certbot; }`. That directory is the host's `/home/ec2-user/certbot-webroot`, mounted into `frontend` at `/var/www/certbot`.
- **certbot's saved renewal method:** `/etc/letsencrypt/renewal/backoffice-nutrition.duckdns.org.conf` records `authenticator = webroot` and `webroot_path = /var/www/certbot`. That's a path **inside the certbot container**, so every renewal must mount the host webroot at exactly that path: `-v /home/ec2-user/certbot-webroot:/var/www/certbot`.
- **The certbot image:** `certbot/certbot@sha256:34ee91d2f43008eb78a007d22f23ed4b2eaa9a454cb27ca2c042b49527a695b4`, the one already on the instance and used for the 2026-11-29 renewal. It's pinned by digest so automated runs can't silently pick up a changed image.

## Manual renewal (what was done on 2026-11-29; zero downtime)

```bash
D=backoffice-nutrition.duckdns.org
IMG=certbot/certbot@sha256:34ee91d2f43008eb78a007d22f23ed4b2eaa9a454cb27ca2c042b49527a695b4
CB="sudo docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/lib/letsencrypt:/var/lib/letsencrypt -v /home/ec2-user/certbot-webroot:/var/www/certbot $IMG"
$CB renew --cert-name $D --webroot -w /var/www/certbot --dry-run --non-interactive      # staging: no effect on the live cert
$CB renew --cert-name $D --webroot -w /var/www/certbot --non-interactive               # real renewal
cd /home/ec2-user/app && sudo docker compose exec -T frontend nginx -t && sudo docker compose exec -T frontend nginx -s reload
```

Root cause of the 2026-11-17 expiry: the certificate was issued once, on 2026-08-19, with `standalone` certbot, and **no renewal job ever existed**. There's no cron (`crontab` isn't installed on Amazon Linux 2023) and no systemd timer. Let's Encrypt no longer sends expiry reminder emails, so nothing warned anyone.

## Proposed automation (NOT INSTALLED: needs owner approval)

A systemd timer runs the renewal twice a day. certbot only renews when the certificate is within 30 days of expiry, so most runs do nothing. nginx is reloaded **only when a certificate was actually renewed**.

**Why the deploy hook writes a marker file:** certbot's `--deploy-hook` runs *inside* the certbot container, which can't reach the host's Docker daemon (and the Docker socket deliberately isn't mounted). So the hook only touches a marker file in the shared `/etc/letsencrypt` volume. The service then reloads nginx on the host if, and only if, the marker exists.

### `/etc/systemd/system/certbot-renew.service`

```ini
[Unit]
Description=Renew Let's Encrypt certificates (webroot) and reload nginx only if renewed
Wants=network-online.target
After=network-online.target docker.service
Requires=docker.service

[Service]
Type=oneshot
# A marker left behind by an interrupted earlier run must not trigger a reload by itself.
ExecStartPre=/usr/bin/rm -f /etc/letsencrypt/.renewed
ExecStart=/usr/bin/docker run --rm --name certbot-renew \
  -v /etc/letsencrypt:/etc/letsencrypt \
  -v /var/lib/letsencrypt:/var/lib/letsencrypt \
  -v /home/ec2-user/certbot-webroot:/var/www/certbot \
  certbot/certbot@sha256:34ee91d2f43008eb78a007d22f23ed4b2eaa9a454cb27ca2c042b49527a695b4 \
  renew --non-interactive --webroot -w /var/www/certbot \
  --deploy-hook "touch /etc/letsencrypt/.renewed"
# Reload nginx only if certbot reported a renewal; validate the config first.
ExecStartPost=/bin/sh -c 'if [ -f /etc/letsencrypt/.renewed ]; then cd /home/ec2-user/app && /usr/bin/docker compose exec -T frontend nginx -t && /usr/bin/docker compose exec -T frontend nginx -s reload && rm -f /etc/letsencrypt/.renewed && echo "nginx reloaded after renewal"; else echo "no renewal - nginx not reloaded"; fi'
```

### `/etc/systemd/system/certbot-renew.timer`

```ini
[Unit]
Description=Twice-daily Let's Encrypt renewal check

[Timer]
OnCalendar=*-*-* 03,15:00:00
RandomizedDelaySec=3600
Persistent=true

[Install]
WantedBy=timers.target
```

- **`RandomizedDelaySec`** spreads the run across an hour, as Let's Encrypt recommends.
- **`Persistent=true`** catches up on a missed run if the instance was stopped.

### Install (owner-approved step, via SSM or SSH)

```bash
# 1. write the two unit files exactly as above to /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemd-analyze verify /etc/systemd/system/certbot-renew.service /etc/systemd/system/certbot-renew.timer
# 2. prove the plumbing end to end, without touching the live certificate (staging):
sudo /usr/bin/docker run --rm -v /etc/letsencrypt:/etc/letsencrypt -v /var/lib/letsencrypt:/var/lib/letsencrypt \
  -v /home/ec2-user/certbot-webroot:/var/www/certbot certbot/certbot@sha256:34ee91d2f43008eb78a007d22f23ed4b2eaa9a454cb27ca2c042b49527a695b4 \
  renew --non-interactive --webroot -w /var/www/certbot --dry-run
# 3. run the real service once. The certificate isn't due (expires 2027-02-27), so this must log "no renewal - nginx not reloaded"
sudo systemctl start certbot-renew.service && sudo journalctl -u certbot-renew.service -n 20 --no-pager
# 4. enable the schedule
sudo systemctl enable --now certbot-renew.timer && systemctl list-timers certbot-renew.timer --no-pager
```

**Expected:** `systemd-analyze verify` prints nothing, the dry run reports "all simulated renewals succeeded", step 3 logs "no renewal - nginx not reloaded", and the timer shows a next run time.

### Verify it keeps working

- `systemctl list-timers certbot-renew.timer`: shows the last and next run.
- `journalctl -u certbot-renew.service --since -2d`: runs twice daily, normally "Certificate not yet due for renewal".
- Around **2027-01-28** (30 days before expiry) the first real renewal should happen and log "nginx reloaded after renewal". Then check from outside: `echo | openssl s_client -servername backoffice-nutrition.duckdns.org -connect backoffice-nutrition.duckdns.org:443 2>/dev/null | openssl x509 -noout -enddate`.
- **Recommended but not part of this change:** an external expiry check (any uptime monitor with TLS-expiry alerts), so a broken timer is noticed before the certificate expires.

### Rollback

The timer only *runs* certbot, so removing it never touches the certificate or nginx:

```bash
sudo systemctl disable --now certbot-renew.timer
sudo rm -f /etc/systemd/system/certbot-renew.service /etc/systemd/system/certbot-renew.timer /etc/letsencrypt/.renewed
sudo systemctl daemon-reload && sudo systemctl reset-failed
```

After rollback, renewal is manual again: use the command block under "Manual renewal" before **2027-02-27**.

### Risks considered

| Risk | Mitigation |
|---|---|
| A renewal runs during a deploy that is recreating `frontend` | The renewal itself doesn't need nginx to be up for long (only the challenge request). If the reload fails, the marker stays, and the next run at most 12 h later reloads it. nginx also reads the new certificate on any container (re)start. |
| A bad nginx config blocks the reload | `nginx -t` runs first, and a failed test leaves the old, still-valid certificate in memory. |
| The Docker Hub image changes or disappears | Pinned by digest. If it disappears, the run fails visibly in `journalctl`, and the external expiry check (recommended) catches it. |
| Port 80 is closed in the security group | HTTP-01 needs port 80. `backoffice-sg` allows 80 from anywhere today, so keep it. |
