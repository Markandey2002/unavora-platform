#!/usr/bin/env bash
# UNAVORA — least-privilege IAM role + instance profile `unavora-ec2-instance` for the existing production instance.
# Run in AWS CloudShell (ap-southeast-2) as an administrator, from a folder that contains this script and iam/*.json.
#
#   export INSTANCE_ID=<production instance id>
#   bash setup-instance-role.sh                # PLAN ONLY (default): read-only calls; prints the rendered policies and
#                                              # exactly what would be created/changed. Changes nothing.
#   bash setup-instance-role.sh --execute      # creates/updates the role, its two inline policies and the instance
#                                              # profile (idempotent: re-running changes only what differs). Does NOT
#                                              # touch the instance.
#   bash setup-instance-role.sh --attach       # associates the profile with the instance (no restart). Refuses if the
#                                              # instance already has a different profile. (upgrade-existing-instance.sh
#                                              # also does this step — use either.)
#   bash setup-instance-role.sh --rollback     # detaches the profile from the instance (if it is ours) and deletes the
#                                              # profile, the inline policies and the role. Touches nothing else.
#
# The role can: register THIS instance with SSM (Session Manager + Run Command), pull the 3 UNAVORA images, read
# parameters under /unavora/production/ by path, upload/read database backups and upload media copies in the backup
# bucket. It cannot: delete anything in S3 (and the bucket policy also forbids it), read other parameters, push images,
# send e-mail (instance-ses-policy.json is deferred, not applied), touch EC2/IAM. Cost: IAM is free.
set -euo pipefail

INSTANCE_ID="${INSTANCE_ID:?set INSTANCE_ID to the id of the production instance}"
REGION="${REGION:-ap-southeast-2}"
ROLE="${ROLE:-unavora-ec2-instance}"
PROFILE="${PROFILE:-unavora-ec2-instance}"
IAM_DIR="${IAM_DIR:-$(cd "$(dirname "$0")" && pwd)/iam}"
MODE="${1:-plan}"
case "$MODE" in plan|--plan|--execute|--attach|--rollback) ;; *) echo "unknown argument: $MODE (use no argument, --execute, --attach or --rollback)"; exit 2;; esac
aws() { command aws --region "$REGION" "$@"; }
say() { printf '\n== %s\n' "$*"; }
confirm() {
  # production-setup.sh --execute already asked the operator once and passes the role name through.
  [ "${UNAVORA_CONFIRMED:-}" = "$ROLE" ] && return 0
  local answer; printf '\n%s\nType the role name %s to continue (anything else aborts): ' "$1" "$ROLE"
  read -r answer; [ "$answer" = "$ROLE" ] || { echo "aborted — nothing changed"; exit 1; }
}
for f in instance-trust.json instance-ssm-agent-policy.json instance-policy.json; do
  [ -f "$IAM_DIR/$f" ] || { echo "missing $IAM_DIR/$f (upload infra/aws/iam next to this script)"; exit 1; }
done
command -v jq > /dev/null || { echo "jq is required (preinstalled in CloudShell)"; exit 1; }

# ---- read-only inspection ------------------------------------------------------------------------------------------
say "Who and where"
ACCOUNT_ID="$(aws sts get-caller-identity --query Account --output text)"
CALLER="$(aws sts get-caller-identity --query Arn --output text)"
[[ "$ACCOUNT_ID" =~ ^[0-9]{12}$ ]] || { echo "could not read the account id — stopping"; exit 1; }
BACKUP_BUCKET="${BACKUP_BUCKET:-unavora-prod-backups-$ACCOUNT_ID}"
echo "account $ACCOUNT_ID · caller $CALLER · region $REGION · instance $INSTANCE_ID · bucket $BACKUP_BUCKET"
INSTANCE_ARCH="$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].Architecture' --output text)"
[ -n "$INSTANCE_ARCH" ] && [ "$INSTANCE_ARCH" != None ] || { echo "instance $INSTANCE_ID not found in $REGION — stopping"; exit 1; }

say "Rendered policies (placeholders replaced)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
for f in instance-trust.json instance-ssm-agent-policy.json instance-policy.json; do
  sed -e "s/ACCOUNT_ID/$ACCOUNT_ID/g" -e "s/REGION/$REGION/g" -e "s/BACKUP_BUCKET/$BACKUP_BUCKET/g" \
      -e "s/INSTANCE_ID/$INSTANCE_ID/g" "$IAM_DIR/$f" > "$WORK/$f"
  jq -e . "$WORK/$f" > /dev/null || { echo "$f is not valid JSON"; exit 1; }
  ! grep -qE 'ACCOUNT_ID|REGION|BACKUP_BUCKET|INSTANCE_ID' "$WORK/$f" || { echo "$f still has a placeholder"; exit 1; }
  echo "--- $f"; jq -c '.Statement[] | {Sid, Action, Resource}' "$WORK/$f"
done

say "Current IAM state"
role_exists=no; trust_same=n/a; runtime_same=missing; agent_same=missing; profile_exists=no; profile_roles=""
if aws iam get-role --role-name "$ROLE" > /dev/null 2>&1; then
  role_exists=yes
  trust_now="$(aws iam get-role --role-name "$ROLE" --query Role.AssumeRolePolicyDocument --output json)"
  [ "$(jq -S . <<<"$trust_now")" = "$(jq -S . "$WORK/instance-trust.json")" ] && trust_same=yes || trust_same=no
  inline="$(aws iam list-role-policies --role-name "$ROLE" --query PolicyNames --output text)"
  attached="$(aws iam list-attached-role-policies --role-name "$ROLE" --query 'AttachedPolicies[].PolicyArn' --output text)"
  for pair in "unavora-runtime:instance-policy.json:runtime_same" "unavora-ssm-agent:instance-ssm-agent-policy.json:agent_same"; do
    IFS=: read -r pname pfile pvar <<<"$pair"
    if grep -qw "$pname" <<<"$inline"; then
      doc="$(aws iam get-role-policy --role-name "$ROLE" --policy-name "$pname" --query PolicyDocument --output json)"
      [ "$(jq -S . <<<"$doc")" = "$(jq -S . "$WORK/$pfile")" ] && printf -v "$pvar" yes || printf -v "$pvar" differs
    fi
  done
  extra_inline="$(tr '\t' '\n' <<<"$inline" | grep -vxE 'unavora-runtime|unavora-ssm-agent|None|' || true)"
  echo "role $ROLE exists · trust identical: $trust_same · unavora-runtime: $runtime_same · unavora-ssm-agent: $agent_same"
  [ -z "$extra_inline" ] || echo "WARNING other inline policies on the role (not managed by this script): $extra_inline"
  [ -z "$attached" ] || [ "$attached" = None ] || echo "WARNING managed policies attached (not managed by this script): $attached"
else
  echo "role $ROLE does not exist"
fi
if aws iam get-instance-profile --instance-profile-name "$PROFILE" > /dev/null 2>&1; then
  profile_exists=yes
  profile_roles="$(aws iam get-instance-profile --instance-profile-name "$PROFILE" --query 'InstanceProfile.Roles[].RoleName' --output text)"
  echo "instance profile $PROFILE exists · roles: ${profile_roles:-none}"
else
  echo "instance profile $PROFILE does not exist"
fi
assoc="$(aws ec2 describe-iam-instance-profile-associations --filters Name=instance-id,Values="$INSTANCE_ID" \
  --query 'IamInstanceProfileAssociations[0].[AssociationId,IamInstanceProfile.Arn,State]' --output text)"
echo "instance association: $assoc"
for r in unavora-api unavora-web unavora-edge; do
  aws ecr describe-repositories --repository-names "$r" > /dev/null 2>&1 && echo "ECR $r: exists" || echo "ECR $r: MISSING"
done
aws s3api head-bucket --bucket "$BACKUP_BUCKET" > /dev/null 2>&1 && echo "bucket $BACKUP_BUCKET: exists" \
  || echo "bucket $BACKUP_BUCKET: not found (create it with production-setup.sh — the role still works once it exists)"

# ---- rollback ---------------------------------------------------------------------------------------------------------
if [ "$MODE" = "--rollback" ]; then
  confirm "ROLLBACK removes the profile from $INSTANCE_ID (if it is $PROFILE) and deletes $PROFILE and $ROLE."
  read -r assoc_id assoc_arn _ <<<"$assoc"
  if [ "$assoc_id" != None ] && [[ "$assoc_arn" == *":instance-profile/$PROFILE" ]]; then
    aws ec2 disassociate-iam-instance-profile --association-id "$assoc_id" > /dev/null; echo "detached from $INSTANCE_ID"
  fi
  if [ "$profile_exists" = yes ]; then
    for r in $profile_roles; do aws iam remove-role-from-instance-profile --instance-profile-name "$PROFILE" --role-name "$r"; done
    aws iam delete-instance-profile --instance-profile-name "$PROFILE"; echo "deleted instance profile $PROFILE"
  fi
  if [ "$role_exists" = yes ]; then
    for p in $(aws iam list-role-policies --role-name "$ROLE" --query PolicyNames --output text); do
      aws iam delete-role-policy --role-name "$ROLE" --policy-name "$p"
    done
    for a in $(aws iam list-attached-role-policies --role-name "$ROLE" --query 'AttachedPolicies[].PolicyArn' --output text); do
      aws iam detach-role-policy --role-name "$ROLE" --policy-arn "$a"
    done
    aws iam delete-role --role-name "$ROLE"; echo "deleted role $ROLE"
  fi
  echo "rollback complete (instance, bucket, ECR and parameters untouched)"; exit 0
fi

# ---- attach -------------------------------------------------------------------------------------------------------------
if [ "$MODE" = "--attach" ]; then
  [ "$profile_exists" = yes ] && grep -qw "$ROLE" <<<"$profile_roles" || { echo "run --execute first (profile/role missing)"; exit 1; }
  read -r assoc_id assoc_arn _ <<<"$assoc"
  if [ "$assoc_id" != None ]; then
    [[ "$assoc_arn" == *":instance-profile/$PROFILE" ]] && { echo "already attached — nothing to do"; exit 0; }
    echo "instance already has a DIFFERENT profile ($assoc_arn) — not replacing it automatically"; exit 1
  fi
  confirm "ATTACH associates $PROFILE with running instance $INSTANCE_ID (no restart, no downtime)."
  aws ec2 associate-iam-instance-profile --instance-id "$INSTANCE_ID" --iam-instance-profile Name="$PROFILE" \
    --query 'IamInstanceProfileAssociation.State' --output text
  echo "attached. The SSM agent registers within ~5 minutes: Systems Manager → Fleet Manager should list $INSTANCE_ID."
  exit 0
fi

# ---- plan / execute -------------------------------------------------------------------------------------------------
say "Planned changes"
n=0; step() { n=$((n + 1)); echo " $n. $*"; }
[ "$role_exists" = yes ] || step "create role $ROLE (trust: ec2.amazonaws.com only, max session 1 h, tag project=unavora)"
[ "$trust_same" = no ] && step "update trust policy of $ROLE to EC2-only"
[ "$agent_same" = yes ] || step "put inline policy unavora-ssm-agent ($agent_same → rendered instance-ssm-agent-policy.json)"
[ "$runtime_same" = yes ] || step "put inline policy unavora-runtime ($runtime_same → rendered instance-policy.json)"
[ "$profile_exists" = yes ] || step "create instance profile $PROFILE"
grep -qw "$ROLE" <<<"$profile_roles" || step "add role $ROLE to instance profile $PROFILE"
[ "$n" -gt 0 ] || echo " nothing to change — role, policies and profile already match"
echo " (the instance is NOT touched by --execute; attach with --attach or during the upgrade)"
if [ -n "$profile_roles" ] && ! grep -qw "$ROLE" <<<"$profile_roles"; then
  echo "STOP: profile $PROFILE already holds another role ($profile_roles) — resolve by hand"; exit 1
fi
[ "$MODE" = "--execute" ] || { echo; echo "PLAN ONLY — no change was made. Re-run with --execute after the owner approves this exact plan."; exit 0; }
[ "$n" -gt 0 ] || exit 0

confirm "EXECUTE applies the $n change(s) above (IAM only, free, no downtime)."
if [ "$role_exists" = no ]; then
  aws iam create-role --role-name "$ROLE" --assume-role-policy-document "file://$WORK/instance-trust.json" \
    --description "UNAVORA production instance: SSM agent, ECR pull, /unavora/production parameters, S3 backups" \
    --max-session-duration 3600 --tags Key=project,Value=unavora Key=environment,Value=production > /dev/null
  echo "created role $ROLE"
elif [ "$trust_same" = no ]; then
  aws iam update-assume-role-policy --role-name "$ROLE" --policy-document "file://$WORK/instance-trust.json"; echo "updated trust"
fi
[ "$agent_same" = yes ] || { aws iam put-role-policy --role-name "$ROLE" --policy-name unavora-ssm-agent \
  --policy-document "file://$WORK/instance-ssm-agent-policy.json"; echo "put unavora-ssm-agent"; }
[ "$runtime_same" = yes ] || { aws iam put-role-policy --role-name "$ROLE" --policy-name unavora-runtime \
  --policy-document "file://$WORK/instance-policy.json"; echo "put unavora-runtime"; }
if [ "$profile_exists" = no ]; then
  aws iam create-instance-profile --instance-profile-name "$PROFILE" --tags Key=project,Value=unavora > /dev/null
  echo "created instance profile $PROFILE"
fi
if ! grep -qw "$ROLE" <<<"$profile_roles"; then
  aws iam add-role-to-instance-profile --instance-profile-name "$PROFILE" --role-name "$ROLE"; echo "added role to profile"
fi
echo "done. IAM changes take ~10 s to propagate. Next: --attach (or the upgrade script's step 9)."
