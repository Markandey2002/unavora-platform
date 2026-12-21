#!/usr/bin/env bash
# ONE-TIME setup of the approved Amazon Linux 2023 EC2 instance for UNAVORA (docs/PRODUCTION_DEPLOYMENT_RUNBOOK.md §3).
# Run as root through Systems Manager -> Session Manager (or as EC2 user data on a new instance). Safe to run again.
# Installs Docker, the Compose plugin, jq and the AWS CLI; adds a swap file; creates /srv/unavora; installs the nightly
# backup timer. It does NOT start the application (the first deployment does) and changes no AWS resources.
set -euo pipefail

COMPOSE_VERSION="v2.29.7"   # pinned; check https://github.com/docker/compose/releases before changing
SWAP_MB="${SWAP_MB:-2048}"   # safety net for memory peaks (first ClamAV signature load, JVM start)

dnf install -y docker jq awscli-2 cronie-noanacron logrotate
systemctl enable --now docker

# Docker Compose v2 plugin (Amazon Linux 2023 does not package it). Verified against the release's own checksum.
arch="$(uname -m)"   # aarch64 (Graviton) or x86_64
plugin_dir=/usr/local/lib/docker/cli-plugins
if ! docker compose version 2>/dev/null | grep -q "${COMPOSE_VERSION#v}"; then
  mkdir -p "$plugin_dir"
  base="https://github.com/docker/compose/releases/download/${COMPOSE_VERSION}"
  tmp="$(mktemp -d)"
  curl -fsSL -o "$tmp/docker-compose-linux-${arch}" "$base/docker-compose-linux-${arch}"
  curl -fsSL -o "$tmp/docker-compose-linux-${arch}.sha256" "$base/docker-compose-linux-${arch}.sha256"
  (cd "$tmp" && sha256sum -c "docker-compose-linux-${arch}.sha256")
  install -m 0755 "$tmp/docker-compose-linux-${arch}" "$plugin_dir/docker-compose"
  rm -rf "$tmp"
fi
docker compose version

# Docker daemon: default log rotation for any container not started by compose; no userland proxy needed.
if [ ! -f /etc/docker/daemon.json ]; then
  cat > /etc/docker/daemon.json <<'EOF'
{ "log-driver": "json-file", "log-opts": { "max-size": "10m", "max-file": "5" }, "live-restore": true }
EOF
  systemctl restart docker
fi

# Swap (not a substitute for RAM; prevents an out-of-memory kill during short peaks).
if ! swapon --show | grep -q /swapfile; then
  dd if=/dev/zero of=/swapfile bs=1M count="$SWAP_MB" status=none
  chmod 600 /swapfile && mkswap /swapfile > /dev/null && swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile swap swap defaults 0 0' >> /etc/fstab
  sysctl -w vm.swappiness=10 > /dev/null && echo 'vm.swappiness=10' > /etc/sysctl.d/90-unavora.conf
fi

# Folders (docs/PRODUCTION_DEPLOYMENT_ARCHITECTURE.md §3). uid 10001 = API container user; 70 = postgres (alpine).
install -d -m 0755 /srv/unavora /srv/unavora/releases /srv/unavora/logs /srv/unavora/letsencrypt /srv/unavora/acme
install -d -m 0700 /srv/unavora/config /srv/unavora/backups
install -d -m 0700 -o 70 -g 70 /srv/unavora/postgres
install -d -m 0755 /srv/unavora/clamav
install -d -m 0750 -o 10001 -g 10001 /srv/unavora/data
install -d -m 0700 -o 10001 -g 10001 /srv/unavora/data/private-uploads
install -d -m 0755 -o 10001 -g 10001 /srv/unavora/data/public-media
chown 100:101 /srv/unavora/clamav 2>/dev/null || true   # clamav user in clamav/clamav-debian

# Nightly backup at 20:30 UTC (02:00 IST) — runs the backup.sh of whatever release is live.
cat > /etc/systemd/system/unavora-backup.service <<'EOF'
[Unit]
Description=UNAVORA database and media backup to S3
After=docker.service
Requires=docker.service

[Service]
Type=oneshot
ExecStart=/bin/bash -c '/srv/unavora/current/backup.sh daily >> /srv/unavora/logs/backup.log 2>&1'
Nice=10
EOF
cat > /etc/systemd/system/unavora-backup.timer <<'EOF'
[Unit]
Description=Nightly UNAVORA backup (02:00 IST)

[Timer]
OnCalendar=*-*-* 20:30:00 UTC
Persistent=true
RandomizedDelaySec=300

[Install]
WantedBy=timers.target
EOF
cat > /etc/logrotate.d/unavora <<'EOF'
/srv/unavora/logs/*.log {
  weekly
  rotate 8
  compress
  missingok
  notifempty
}
EOF
systemctl daemon-reload
systemctl enable --now unavora-backup.timer

# The SSM agent is preinstalled on Amazon Linux 2023; deployments arrive through it.
systemctl enable --now amazon-ssm-agent

echo "Bootstrap complete. Next: SSM parameters (docs/AWS_IAM_SETUP.md §5), then the first deployment."
