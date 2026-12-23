#!/usr/bin/env bash
# UNAVORA — one-shot AWS setup for the basic production launch on the EXISTING instance (D-051). AWS CloudShell, Sydney.
#
#   export INSTANCE_ID=<production instance id>
#   bash production-setup.sh             # PLAN ONLY (default): read-only checks; prints what is missing and what would change
#   bash production-setup.sh --execute   # creates only what is missing, after you type the instance id once
#
# Idempotent and non-destructive: every step checks first; nothing is deleted; existing SSM parameters (secrets, DB
# passwords) are NEVER overwritten; existing security-group rules, roles, bucket and user pool are kept as they are.
# Secrets are generated inside CloudShell straight into SSM SecureString parameters and never printed.
# Does NOT: create an EC2 instance, touch DNS/Hostinger, enable e-mail/WhatsApp, deploy the application, remove SSH.
#
# Steps: 1 security group 80/443 · 2 instance role + attach (setup-instance-role.sh) · 3 GitHub OIDC provider + build
# and deploy roles · 4 ECR lifecycle/scan · 5 S3 backup bucket · 6 Cognito staff user pool · 7 SSM parameters ·
# 8 Session Manager check + bootstrap (Docker, Compose, swap, /srv/unavora, backup timer) through Run Command.
set -euo pipefail

INSTANCE_ID="${INSTANCE_ID:?set INSTANCE_ID to the id of the production instance}"
REGION="${REGION:-ap-southeast-2}"
DOMAIN="${DOMAIN:-uainfrarealestate.com}"
ACME_EMAIL="${ACME_EMAIL:-Rahul.Shukla@uainfrarealestate.com}"   # Let's Encrypt expiry notices
EMAIL_REPLY_TO="${EMAIL_REPLY_TO:-Rahul.Shukla@uainfrarealestate.com}"
HERE="$(cd "$(dirname "$0")" && pwd)"
BOOTSTRAP="${BOOTSTRAP:-$HERE/../ec2/bootstrap.sh}"
MODE="${1:-plan}"
case "$MODE" in plan|--plan|--execute) ;; *) echo "unknown argument: $MODE (use no argument or --execute)"; exit 2;; esac
EXEC=no; [ "$MODE" = "--execute" ] && EXEC=yes
export AWS_REGION="$REGION" AWS_DEFAULT_REGION="$REGION"
aws() { command aws --region "$REGION" "$@"; }
say() { printf '\n== %s\n' "$*"; }
ok() { echo "  ok    $*"; }
todo() { CHANGES=$((CHANGES + 1)); if [ "$EXEC" = yes ]; then echo "  DO    $*"; else echo "  WOULD $*"; fi; }
CHANGES=0
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
for f in iam/github-oidc-trust-build.json iam/github-build-policy.json iam/github-oidc-trust-production.json \
         iam/github-deploy-production-policy.json s3/backup-lifecycle.json s3/backup-bucket-policy.json \
         ecr/lifecycle-policy.json setup-instance-role.sh; do
  [ -f "$HERE/$f" ] || { echo "missing $HERE/$f — upload the whole infra folder (zip) and run from infra/aws"; exit 1; }
done
[ -f "$BOOTSTRAP" ] || { echo "missing $BOOTSTRAP"; exit 1; }
command -v jq > /dev/null && command -v openssl > /dev/null || { echo "jq and openssl are required (CloudShell has both)"; exit 1; }

# ---- 0. who/where + the instance ---------------------------------------------------------------------------------
say "0. Account and instance"
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
[[ "$ACCOUNT_ID" =~ ^[0-9]{12}$ ]] || { echo "cannot read the account id"; exit 1; }
BUCKET="${BACKUP_BUCKET:-unavora-prod-backups-$ACCOUNT_ID}"
echo "  account $ACCOUNT_ID · region $REGION · caller $(aws sts get-caller-identity --query Arn --output text)"
read -r STATE TYPE ARCH PUBIP SG < <(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --query \
  'Reservations[0].Instances[0].[State.Name,InstanceType,Architecture,PublicIpAddress,SecurityGroups[0].GroupId]' --output text)
[ -n "${SG:-}" ] && [ "$SG" != None ] || { echo "instance $INSTANCE_ID not found in $REGION"; exit 1; }
ROOTVOL="$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --query \
  'Reservations[0].Instances[0].BlockDeviceMappings[0].Ebs.VolumeId' --output text)"
read -r VSIZE VENC < <(aws ec2 describe-volumes --volume-ids "$ROOTVOL" --query 'Volumes[0].[Size,Encrypted]' --output text)
EIP="$(aws ec2 describe-addresses --filters Name=instance-id,Values="$INSTANCE_ID" --query 'Addresses[0].PublicIp' --output text)"
echo "  instance $INSTANCE_ID: $STATE · $TYPE · $ARCH · public IP $PUBIP (Elastic IP: $EIP) · root ${VSIZE} GiB encrypted=$VENC · SG $SG"
[ "$ARCH" = x86_64 ] || { echo "  images are built for linux/amd64; this instance is $ARCH — stop"; exit 1; }
case "$TYPE" in t3.small|t3.medium) ok "instance type $TYPE";; *) echo "  NOTE  type is $TYPE (2 GiB+ expected: run upgrade-existing-instance.sh first)";; esac
[ "$EIP" != None ] || echo "  NOTE  no Elastic IP: the public IP changes on every stop/start (upgrade-existing-instance.sh allocates one)"
[ "$STATE" = running ] || { echo "  instance is $STATE — start it first"; exit 1; }

if [ "$EXEC" = yes ]; then
  printf '\nThis creates only what is missing (IAM, bucket, user pool, parameters, SG rules 80/443) and bootstraps the\ninstance (no restart). Type the instance id %s to continue: ' "$INSTANCE_ID"
  read -r answer; [ "$answer" = "$INSTANCE_ID" ] || { echo "aborted — nothing changed"; exit 1; }
fi

# ---- 1. security group ---------------------------------------------------------------------------------------------
say "1. Security group $SG (public: 80, 443 only)"
rules="$(aws ec2 describe-security-group-rules --filters Name=group-id,Values="$SG" --query \
  'SecurityGroupRules[?IsEgress==`false`].[FromPort,ToPort,CidrIpv4,CidrIpv6]' --output text)"
for port in 80 443; do
  if awk -v p="$port" '$1<=p && $2>=p && ($3=="0.0.0.0/0")' <<<"$rules" | grep -q .; then ok "port $port open to the internet"
  else todo "allow tcp/$port from 0.0.0.0/0"
    [ "$EXEC" = no ] || aws ec2 authorize-security-group-ingress --group-id "$SG" --ip-permissions \
      "IpProtocol=tcp,FromPort=$port,ToPort=$port,IpRanges=[{CidrIp=0.0.0.0/0,Description=unavora-$port}]" > /dev/null
  fi
done
awk '$1<=22 && $2>=22' <<<"$rules" | grep -q . && echo "  NOTE  SSH (22) is open: remove it only after Session Manager works (not done by this script)"
awk '($1<=5432 && $2>=5432) || ($1<=8080 && $2>=8081) || ($1<=3000 && $2>=3000)' <<<"$rules" | grep -q . \
  && echo "  WARN  an inbound rule covers 3000/5432/8080-8081 — compose binds those to 127.0.0.1, but remove the rule"

# ---- 2. instance role ----------------------------------------------------------------------------------------------
say "2. Instance role unavora-ec2-instance (setup-instance-role.sh)"
if [ "$EXEC" = yes ]; then
  UNAVORA_CONFIRMED=unavora-ec2-instance bash "$HERE/setup-instance-role.sh" --execute | sed -n '/Planned changes/,$p'
  for i in 1 2 3 4 5 6 7 8 9; do   # a brand-new instance profile needs a few seconds before EC2 accepts it
    if UNAVORA_CONFIRMED=unavora-ec2-instance bash "$HERE/setup-instance-role.sh" --attach > "$W/attach.log" 2>&1; then
      tail -2 "$W/attach.log"; break; fi
    [ "$i" = 9 ] && { tail -5 "$W/attach.log"; echo "  could not attach the instance profile — re-run --execute in a minute"; exit 1; }
    sleep 10
  done
else
  bash "$HERE/setup-instance-role.sh" | sed -n '/Current IAM state/,/^PLAN ONLY/p' | grep -v '^PLAN ONLY' | grep -v '^$'
fi

# ---- 3. GitHub OIDC + roles ----------------------------------------------------------------------------------------
say "3. GitHub Actions OIDC provider and roles"
render() { sed -e "s/ACCOUNT_ID/$ACCOUNT_ID/g" -e "s/REGION/$REGION/g" -e "s/BACKUP_BUCKET/$BUCKET/g" \
  -e "s/PRODUCTION_INSTANCE_ID/$INSTANCE_ID/g" "$HERE/$1" > "$W/$(basename "$1")"; jq -e . "$W/$(basename "$1")" > /dev/null; }
for f in iam/github-oidc-trust-build.json iam/github-build-policy.json iam/github-oidc-trust-production.json \
         iam/github-deploy-production-policy.json s3/backup-bucket-policy.json; do render "$f"; done
OIDC_ARN="arn:aws:iam::$ACCOUNT_ID:oidc-provider/token.actions.githubusercontent.com"
if aws iam get-open-id-connect-provider --open-id-connect-provider-arn "$OIDC_ARN" > /dev/null 2>&1; then ok "OIDC provider exists"
else todo "create OIDC provider token.actions.githubusercontent.com (audience sts.amazonaws.com)"
  [ "$EXEC" = no ] || aws iam create-open-id-connect-provider --url https://token.actions.githubusercontent.com \
    --client-id-list sts.amazonaws.com --thumbprint-list 6938fd4d98bab03faadb97b34396831e3780aea1 > /dev/null
fi
github_role() {   # github_role <name> <trust.json> <policy-name> <policy.json>
  if aws iam get-role --role-name "$1" > /dev/null 2>&1; then
    ok "role $1 exists"
    cur="$(aws iam get-role-policy --role-name "$1" --policy-name "$3" --query PolicyDocument --output json 2>/dev/null || echo '{}')"
    if [ "$(jq -S . <<<"$cur")" != "$(jq -S . "$W/$4")" ]; then todo "update inline policy $3 on $1"
      [ "$EXEC" = no ] || aws iam put-role-policy --role-name "$1" --policy-name "$3" --policy-document "file://$W/$4"; fi
    trust="$(aws iam get-role --role-name "$1" --query Role.AssumeRolePolicyDocument --output json)"
    if [ "$(jq -S . <<<"$trust")" != "$(jq -S . "$W/$2")" ]; then todo "update trust policy of $1"
      [ "$EXEC" = no ] || aws iam update-assume-role-policy --role-name "$1" --policy-document "file://$W/$2"; fi
  else
    todo "create role $1 + inline policy $3"
    if [ "$EXEC" = yes ]; then
      aws iam create-role --role-name "$1" --assume-role-policy-document "file://$W/$2" --max-session-duration 3600 \
        --tags Key=project,Value=unavora > /dev/null
      aws iam put-role-policy --role-name "$1" --policy-name "$3" --policy-document "file://$W/$4"
    fi
  fi
}
github_role unavora-github-build github-oidc-trust-build.json ecr-push github-build-policy.json
github_role unavora-github-deploy-production github-oidc-trust-production.json ssm-deploy github-deploy-production-policy.json

# ---- 4. ECR ------------------------------------------------------------------------------------------------------------
say "4. ECR repositories"
for r in unavora-api unavora-web unavora-edge; do
  if ! aws ecr describe-repositories --repository-names "$r" > /dev/null 2>&1; then
    echo "  MISSING repository $r (expected to exist — not created by this script)"; continue; fi
  scan="$(aws ecr describe-repositories --repository-names "$r" --query 'repositories[0].imageScanningConfiguration.scanOnPush' --output text)"
  [ "$scan" = True ] && ok "$r scan-on-push" || { todo "enable scan-on-push on $r (free basic scan)"
    [ "$EXEC" = no ] || aws ecr put-image-scanning-configuration --repository-name "$r" --image-scanning-configuration scanOnPush=true > /dev/null; }
  if aws ecr get-lifecycle-policy --repository-name "$r" > /dev/null 2>&1; then ok "$r lifecycle policy present"
  else todo "set lifecycle policy on $r (untagged after 3 days, keep 15 images)"
    [ "$EXEC" = no ] || aws ecr put-lifecycle-policy --repository-name "$r" --lifecycle-policy-text "file://$HERE/ecr/lifecycle-policy.json" > /dev/null; fi
done

# ---- 5. S3 backup bucket ---------------------------------------------------------------------------------------------
say "5. Backup bucket $BUCKET"
if aws s3api head-bucket --bucket "$BUCKET" > /dev/null 2>&1; then ok "bucket exists (settings left unchanged)"
else
  todo "create private bucket $BUCKET: block public access, owner-enforced, SSE-S3, versioning, lifecycle, TLS-only/no-delete policy"
  if [ "$EXEC" = yes ]; then
    aws s3api create-bucket --bucket "$BUCKET" --create-bucket-configuration LocationConstraint="$REGION" > /dev/null
    aws s3api put-public-access-block --bucket "$BUCKET" --public-access-block-configuration \
      BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
    aws s3api put-bucket-ownership-controls --bucket "$BUCKET" --ownership-controls 'Rules=[{ObjectOwnership=BucketOwnerEnforced}]'
    aws s3api put-bucket-encryption --bucket "$BUCKET" --server-side-encryption-configuration \
      '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"},"BucketKeyEnabled":true}]}'
    aws s3api put-bucket-versioning --bucket "$BUCKET" --versioning-configuration Status=Enabled
    aws s3api put-bucket-lifecycle-configuration --bucket "$BUCKET" --lifecycle-configuration "file://$HERE/s3/backup-lifecycle.json"
    aws s3api put-bucket-policy --bucket "$BUCKET" --policy "file://$W/backup-bucket-policy.json"
  fi
fi

# ---- 6. Cognito (staff sign-in) ----------------------------------------------------------------------------------------
say "6. Cognito user pool for staff sign-in (invitation only, TOTP MFA required)"
POOL_NAME=unavora-staff-production
POOL_ID="$(aws cognito-idp list-user-pools --max-results 60 --query "UserPools[?Name=='$POOL_NAME'].Id | [0]" --output text)"
if [ "$POOL_ID" != None ] && [ -n "$POOL_ID" ]; then ok "user pool $POOL_ID exists"
else
  todo "create user pool $POOL_NAME (admin-created users only, TOTP MFA ON, strong passwords, email sign-in)"
  if [ "$EXEC" = yes ]; then
    POOL_ID="$(aws cognito-idp create-user-pool --pool-name "$POOL_NAME" --mfa-configuration ON \
      --software-token-mfa-configuration Enabled=true --username-attributes email --auto-verified-attributes email \
      --admin-create-user-config AllowAdminCreateUserOnly=true \
      --policies 'PasswordPolicy={MinimumLength=12,RequireUppercase=true,RequireLowercase=true,RequireNumbers=true,RequireSymbols=true,TemporaryPasswordValidityDays=3}' \
      --account-recovery-setting 'RecoveryMechanisms=[{Priority=1,Name=verified_email}]' \
      --deletion-protection ACTIVE --user-pool-tags project=unavora --query UserPool.Id --output text)"
    echo "  created $POOL_ID"
  else POOL_ID="<new-pool-id>"; fi
fi
COGNITO_DOMAIN="unavora-staff-$ACCOUNT_ID"
if [ "$POOL_ID" = "<new-pool-id>" ] || [ "$(aws cognito-idp describe-user-pool --user-pool-id "$POOL_ID" --query UserPool.Domain --output text)" = None ]; then
  todo "create sign-in domain $COGNITO_DOMAIN.auth.$REGION.amazoncognito.com (classic hosted UI)"
  [ "$EXEC" = no ] || aws cognito-idp create-user-pool-domain --user-pool-id "$POOL_ID" --domain "$COGNITO_DOMAIN" --managed-login-version 1 > /dev/null
else ok "sign-in domain present"; fi
CLIENT_ID=None
[ "$POOL_ID" = "<new-pool-id>" ] || CLIENT_ID="$(aws cognito-idp list-user-pool-clients --user-pool-id "$POOL_ID" --max-results 60 \
  --query "UserPoolClients[?ClientName=='unavora-crm'].ClientId | [0]" --output text)"
if [ "$CLIENT_ID" != None ] && [ -n "$CLIENT_ID" ]; then ok "app client unavora-crm exists"
else
  todo "create app client unavora-crm (secret, authorization code + PKCE, scope openid, callback https://$DOMAIN/_bff/staff/callback)"
  [ "$EXEC" = no ] || CLIENT_ID="$(aws cognito-idp create-user-pool-client --user-pool-id "$POOL_ID" --client-name unavora-crm \
    --generate-secret --allowed-o-auth-flows code --allowed-o-auth-scopes openid email --allowed-o-auth-flows-user-pool-client \
    --supported-identity-providers COGNITO --callback-urls "https://$DOMAIN/_bff/staff/callback" \
    --logout-urls "https://$DOMAIN/_bff/staff/signed-out" --prevent-user-existence-errors ENABLED \
    --explicit-auth-flows ALLOW_REFRESH_TOKEN_AUTH --id-token-validity 60 --access-token-validity 60 \
    --token-validity-units IdToken=minutes,AccessToken=minutes --query UserPoolClient.ClientId --output text)"
fi
ISSUER="https://cognito-idp.$REGION.amazonaws.com/$POOL_ID"

# ---- 7. SSM parameters -------------------------------------------------------------------------------------------------
say "7. SSM parameters /unavora/production/* (existing parameters are never overwritten)"
EXISTING="$(aws ssm get-parameters-by-path --path /unavora/production/ --recursive --query 'Parameters[].Name' --output text | tr '\t' '\n')"
has() { grep -qx "$1" <<<"$EXISTING"; }
rand() { openssl rand -base64 64 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"; }
secret_value() { aws ssm get-parameter --name "$1" --with-decryption --query Parameter.Value --output text; }
put() {   # put <name> <String|SecureString> <value> — value is never printed
  local name="/unavora/production/$1"
  if has "$name"; then ok "$name"; return; fi
  todo "create $name ($2)"
  [ "$EXEC" = no ] || aws ssm put-parameter --name "$name" --type "$2" --value "$3" --tier Standard > /dev/null
}
shared_secret() {   # shared_secret <len> <first> <second>: one value for two parameters (reuses an existing one)
  local v=""
  if has "/unavora/production/$2"; then v="$([ "$EXEC" = yes ] && secret_value "/unavora/production/$2" || echo x)"
  elif has "/unavora/production/$3"; then v="$([ "$EXEC" = yes ] && secret_value "/unavora/production/$3" || echo x)"
  else v="$([ "$EXEC" = yes ] && rand "$1" || echo x)"; fi
  put "$2" SecureString "$v"; put "$3" SecureString "$v"; v=""
}
shared_secret 40 db/APP_DB_PASSWORD api/DB_PASSWORD
shared_secret 56 api/INTERNAL_SERVICE_TOKEN web/INTERNAL_SERVICE_TOKEN
put db/POSTGRES_PASSWORD SecureString "$([ "$EXEC" = yes ] && rand 40 || echo x)"
put api/OTP_HMAC_SECRET SecureString "$([ "$EXEC" = yes ] && rand 56 || echo x)"
if has /unavora/production/api/STAFF_OIDC_CLIENT_SECRET; then ok "/unavora/production/api/STAFF_OIDC_CLIENT_SECRET"
else
  todo "create /unavora/production/api/STAFF_OIDC_CLIENT_SECRET (SecureString, copied from the app client)"
  [ "$EXEC" = no ] || aws ssm put-parameter --name /unavora/production/api/STAFF_OIDC_CLIENT_SECRET --type SecureString --tier Standard \
    --value "$(aws cognito-idp describe-user-pool-client --user-pool-id "$POOL_ID" --client-id "$CLIENT_ID" --query UserPoolClient.ClientSecret --output text)" > /dev/null
fi
put api/CORS_ALLOWED_ORIGINS String "https://$DOMAIN"
put api/OIDC_ISSUER_URI String "$ISSUER"
put api/STAFF_AUTH_MODE String oidc
put api/STAFF_OIDC_ISSUER_URI String "$ISSUER"
put api/STAFF_OIDC_CLIENT_ID String "$CLIENT_ID"
put api/STAFF_OIDC_REDIRECT_URI String "https://$DOMAIN/_bff/staff/callback"
put api/STAFF_OIDC_POST_LOGOUT_REDIRECT_URI String "https://$DOMAIN/_bff/staff/signed-out"
# The CRM may rely on the pool's second factor only while the pool requires it for every sign-in: MFA "ON" and no
# remembered devices (those can skip the second factor).
MFA_CONFIG="ON None"
[ "$POOL_ID" = "<new-pool-id>" ] || MFA_CONFIG="$(aws cognito-idp describe-user-pool --user-pool-id "$POOL_ID" \
  --query "join(' ', [UserPool.MfaConfiguration, UserPool.DeviceConfiguration && 'devices' || 'None'])" --output text)"
put api/STAFF_OIDC_MFA_ENFORCED String "$([ "$MFA_CONFIG" = "ON None" ] && echo true || echo false)"
put api/CUSTOMER_GOOGLE_MODE String disabled
put api/WHATSAPP_OTP_MODE String disabled
put api/NOTIFICATIONS_ENABLED String false
put api/EMAIL_PROVIDER String disabled
put api/SES_ENABLED String false
put api/SES_REGION String "$REGION"
put api/EMAIL_FROM String "noreply@$DOMAIN"
put api/EMAIL_REPLY_TO String "$EMAIL_REPLY_TO"
put api/WHATSAPP_PROVIDER String disabled
put api/WHATSAPP_ENABLED String false
put api/DB_POOL_MAX String 8
put web/CUSTOMER_AUTH_MODE String disabled
put deploy/DOMAIN String "$DOMAIN"
put deploy/ACME_EMAIL String "$ACME_EMAIL"
put deploy/ACME_ENABLED String false
put deploy/WWW_REDIRECT String true
put deploy/HSTS_MAX_AGE String 86400
put deploy/BACKUP_BUCKET String "$BUCKET"
put deploy/LIVE_EMAIL_APPROVED String no
put deploy/LIVE_WHATSAPP_APPROVED String no

# ---- 8. Session Manager + bootstrap --------------------------------------------------------------------------------------
say "8. Session Manager and instance bootstrap"
ping_status() { aws ssm describe-instance-information --filters "Key=InstanceIds,Values=$INSTANCE_ID" \
  --query 'InstanceInformationList[0].PingStatus' --output text 2>/dev/null || echo None; }
PING="$(ping_status)"
if [ "$EXEC" = yes ] && [ "$PING" != Online ]; then
  echo "  waiting up to 10 minutes for the SSM agent to pick up the new role…"
  for _ in $(seq 1 40); do PING="$(ping_status)"; [ "$PING" = Online ] && break; sleep 15; done
fi
echo "  SSM status: $PING"
if [ "$PING" != Online ]; then
  [ "$EXEC" = yes ] && echo "  NOT ONLINE: check outbound 443 in $SG and /var/log/amazon/ssm/errors.log (SSH), or reboot the instance (≈1 min, nothing runs yet); then re-run --execute"
  [ "$EXEC" = no ] && echo "  (becomes Online after step 2 attaches the role; bootstrap runs then)"
else
  todo "run bootstrap.sh on the instance via Run Command (idempotent: Docker, Compose, jq, AWS CLI, 2 GiB swap, /srv/unavora, backup timer)"
  if [ "$EXEC" = yes ]; then
    b64="$(base64 -w0 "$BOOTSTRAP")"
    cmd_id="$(aws ssm send-command --instance-ids "$INSTANCE_ID" --document-name AWS-RunShellScript --comment "unavora bootstrap" \
      --parameters "$(jq -n --arg s "set -e; echo $b64 | base64 -d > /root/unavora-bootstrap.sh; bash /root/unavora-bootstrap.sh" \
        '{commands:[$s], executionTimeout:["1200"]}')" --query Command.CommandId --output text)"
    for _ in $(seq 1 80); do
      st="$(aws ssm get-command-invocation --command-id "$cmd_id" --instance-id "$INSTANCE_ID" --query Status --output text 2>/dev/null || echo Pending)"
      case "$st" in Success|Failed|Cancelled|TimedOut) break;; esac; sleep 15
    done
    echo "  bootstrap: $st"
    aws ssm get-command-invocation --command-id "$cmd_id" --instance-id "$INSTANCE_ID" --query StandardOutputContent --output text | tail -8
    [ "$st" = Success ] || { aws ssm get-command-invocation --command-id "$cmd_id" --instance-id "$INSTANCE_ID" --query StandardErrorContent --output text | tail -15; exit 1; }
  fi
fi

say "Summary"
if [ "$EXEC" = yes ]; then echo "  applied $CHANGES change(s). Next: merge PR #6 → CI → deploy-production → approve in GitHub."
else echo "  $CHANGES change(s) needed. PLAN ONLY — nothing was changed. Re-run with --execute to apply them."; fi
