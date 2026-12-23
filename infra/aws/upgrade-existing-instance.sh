#!/usr/bin/env bash
# UNAVORA — upgrade the EXISTING instance in place (owner decision 2026-12-21: same instance, same region, 2–4 GiB).
# Instance id and region stay the same. Run in AWS CloudShell (ap-southeast-2) as an administrator — NOT as root user.
#
#   export INSTANCE_ID=<production instance id>
#   bash upgrade-existing-instance.sh                 # PLAN ONLY (default): only ec2 describe-* calls, prints every change
#                                                     # (safest: run it with a ReadOnlyAccess role — then it CANNOT change anything)
#   bash upgrade-existing-instance.sh --execute       # performs the steps below after typing the instance id; stops at the first error
#   bash upgrade-existing-instance.sh --rollback      # puts the ORIGINAL root volume and type back (see the end)
#
# What --execute does:
#   1. snapshot of the current 8 GiB root volume (kept; never deleted by this script)          ~ US$0.40/month
#   2. encrypted copy of that snapshot (default aws/ebs key)                                   ~ US$0.40/month
#   3. new 30 GiB gp3 ENCRYPTED volume from the encrypted copy, same AZ (NEW_SIZE_GIB)          US$2.88/month
#   4. STOP the instance (downtime starts; nothing is running on it today)
#   5. change type t3.micro -> TARGET_TYPE (default t3.small)                                  +US$9.64/month
#   6. detach the old root volume (KEPT, detached, tagged) and attach the new one as root
#   7. START, wait for status checks (cloud-init grows the XFS root filesystem to the new size)
#   8. allocate + associate an Elastic IP (stable address for DNS; same US$3.65/month as today's address)
#   9. attach the instance profile unavora-ec2-instance (must exist: setup-instance-role.sh) — enables SSM
# Expected downtime: 5–10 minutes. The public IP is RELEASED at stop (dynamic address); the Elastic IP
# replaces it. Nothing is deleted: the old volume and both snapshots stay until the owner removes them.
set -euo pipefail

INSTANCE_ID="${INSTANCE_ID:?set INSTANCE_ID to the id of the production instance}"
REGION="${REGION:-ap-southeast-2}"
TARGET_TYPE="${TARGET_TYPE:-t3.small}"          # t3.small (2 GiB) or t3.medium (4 GiB) — owner-approved range
NEW_SIZE_GIB="${NEW_SIZE_GIB:-30}"     # owner: ~30 GiB (measured need about 10 GiB); can be grown online later, never shrunk
PROFILE_NAME="${PROFILE_NAME:-unavora-ec2-instance}"
MODE="${1:-plan}"
case "$MODE" in plan|--plan|--execute|--rollback) ;; *) echo "unknown argument: $MODE (use no argument, --execute or --rollback)"; exit 2;; esac
aws() { command aws --region "$REGION" "$@"; }
say() { printf '\n== %s\n' "$*"; }

case "$TARGET_TYPE" in t3.small|t3.medium) ;; *) echo "TARGET_TYPE must be t3.small or t3.medium (approved range)"; exit 2;; esac

# ---- current state (read-only) ----------------------------------------------------------------------------------
say "Current state ($REGION)"
read -r STATE TYPE AZ ARCH PUBIP ROOTDEV < <(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" \
  --query 'Reservations[0].Instances[0].[State.Name,InstanceType,Placement.AvailabilityZone,Architecture,PublicIpAddress,RootDeviceName]' --output text)
VOL="$(aws ec2 describe-instances --instance-ids "$INSTANCE_ID" \
  --query "Reservations[0].Instances[0].BlockDeviceMappings[?DeviceName=='$ROOTDEV'].Ebs.VolumeId | [0]" --output text)"
read -r VSIZE VTYPE VENC < <(aws ec2 describe-volumes --volume-ids "$VOL" --query 'Volumes[0].[Size,VolumeType,Encrypted]' --output text)
CREDITS="$(aws ec2 describe-instance-credit-specifications --instance-ids "$INSTANCE_ID" --query 'InstanceCreditSpecifications[0].CpuCredits' --output text)"
PROFILE_NOW="$(aws ec2 describe-iam-instance-profile-associations --filters Name=instance-id,Values="$INSTANCE_ID" \
  --query 'IamInstanceProfileAssociations[0].IamInstanceProfile.Arn' --output text)"
EIP_NOW="$(aws ec2 describe-addresses --filters Name=instance-id,Values="$INSTANCE_ID" --query 'Addresses[0].PublicIp' --output text)"
cat <<EOF
instance        $INSTANCE_ID  state=$STATE  type=$TYPE  az=$AZ  arch=$ARCH
public IPv4     $PUBIP  (Elastic IP attached: $EIP_NOW)
root volume     $VOL  ${VSIZE} GiB $VTYPE  encrypted=$VENC  device=$ROOTDEV
CPU credits     $CREDITS   (unlimited = surplus credits billed at US\$0.05 per vCPU-hour above baseline)
instance role   $PROFILE_NOW
EOF
for v in STATE TYPE AZ ARCH ROOTDEV VOL VSIZE VTYPE VENC; do
  [ -n "${!v:-}" ] && [ "${!v}" != None ] || { echo "could not read $v from AWS (credentials/region/permissions?) — stopping"; exit 1; }
done
[ "$ARCH" = x86_64 ] || { echo "unexpected architecture $ARCH: t3 needs x86_64"; exit 1; }
confirm() {   # mutating modes only: the operator must type the instance id
  local answer; printf '\n%s\nType the instance id %s to continue (anything else aborts): ' "$1" "$INSTANCE_ID"
  read -r answer; [ "$answer" = "$INSTANCE_ID" ] || { echo "aborted — nothing changed"; exit 1; }
}

if [ "$MODE" = "--rollback" ]; then
  OLD="$(aws ec2 describe-volumes --filters Name=tag:unavora-role,Values=original-root Name=tag:unavora-instance,Values="$INSTANCE_ID" \
    --query 'Volumes[0].VolumeId' --output text)"
  [ "$OLD" != None ] || { echo "no volume tagged unavora-role=original-root"; exit 1; }
  confirm "ROLLBACK will STOP $INSTANCE_ID (downtime) and put back root volume $OLD and type t3.micro."
  say "ROLLBACK: stop, swap root back to $OLD, type t3.micro, start (new volume $VOL is detached and KEPT)"
  aws ec2 stop-instances --instance-ids "$INSTANCE_ID" > /dev/null; aws ec2 wait instance-stopped --instance-ids "$INSTANCE_ID"
  aws ec2 detach-volume --volume-id "$VOL" > /dev/null; aws ec2 wait volume-available --volume-ids "$VOL"
  aws ec2 attach-volume --volume-id "$OLD" --instance-id "$INSTANCE_ID" --device "$ROOTDEV" > /dev/null
  aws ec2 wait volume-in-use --volume-ids "$OLD"
  aws ec2 modify-instance-attribute --instance-id "$INSTANCE_ID" --instance-type "{\"Value\":\"t3.micro\"}"
  aws ec2 start-instances --instance-ids "$INSTANCE_ID" > /dev/null; aws ec2 wait instance-status-ok --instance-ids "$INSTANCE_ID"
  echo "rolled back; Elastic IP (if any) stays associated"
  exit 0
fi

say "Planned changes"
cat <<EOF
 1. snapshot $VOL (${VSIZE} GiB) -> tag unavora-upgrade=pre-upgrade
 2. copy snapshot with encryption (aws/ebs key)$( [ "$VENC" = True ] && echo " — SKIPPED: already encrypted")
 3. create ${NEW_SIZE_GIB} GiB gp3 encrypted volume in $AZ from the encrypted copy
 4. stop $INSTANCE_ID               (downtime starts; public IP $PUBIP is released)
 5. type $TYPE -> $TARGET_TYPE
 6. detach $VOL (kept, tag unavora-role=original-root) ; attach new volume as $ROOTDEV
 7. start; wait for both status checks
 8. Elastic IP: $( [ "$EIP_NOW" = None ] && echo "allocate + associate" || echo "already $EIP_NOW — kept")
 9. instance profile: $( [ "$PROFILE_NOW" = None ] && echo "associate $PROFILE_NAME" || echo "already set — kept")
Recurring cost after the change (list prices, Sydney, before 18 % GST):
  $TARGET_TYPE $( [ "$TARGET_TYPE" = t3.small ] && echo "US\$19.27" || echo "US\$38.54")/month · gp3 ${NEW_SIZE_GIB} GiB US\$$(awk "BEGIN{printf \"%.2f\", $NEW_SIZE_GIB*0.096}") · IPv4 US\$3.65 · 2 snapshots ≈ US\$0.80
EOF
[ "$MODE" = "--execute" ] || { echo; echo "PLAN ONLY — no change was made. Re-run with --execute after the owner approves this exact plan."; exit 0; }
PRIOR="$(aws ec2 describe-volumes --filters Name=tag:unavora-role,Values=original-root Name=tag:unavora-instance,Values="$INSTANCE_ID" \
  --query 'Volumes[0].VolumeId' --output text)"
[ "$PRIOR" = None ] || { echo "volume $PRIOR is already tagged original-root: an upgrade ran before — finish or roll back by hand, do not re-run"; exit 1; }
confirm "EXECUTE will create snapshots and a volume, STOP $INSTANCE_ID (≈ 5–10 min downtime, public IP $PUBIP released), change it to $TARGET_TYPE and swap its root volume."

# ---- execute -----------------------------------------------------------------------------------------------------
tagspec() { echo "ResourceType=$1,Tags=[{Key=Name,Value=unavora-$2},{Key=unavora-instance,Value=$INSTANCE_ID},{Key=unavora-upgrade,Value=$2}]"; }
say "1. snapshot"
SNAP="$(aws ec2 create-snapshot --volume-id "$VOL" --description "UNAVORA pre-upgrade root $INSTANCE_ID" \
  --tag-specifications "$(tagspec snapshot pre-upgrade)" --query SnapshotId --output text)"
aws ec2 wait snapshot-completed --snapshot-ids "$SNAP"; echo "snapshot $SNAP completed"
if [ "$VENC" = True ]; then ENC_SNAP="$SNAP"; else
  say "2. encrypted copy"
  ENC_SNAP="$(aws ec2 copy-snapshot --source-region "$REGION" --source-snapshot-id "$SNAP" --encrypted \
    --description "UNAVORA pre-upgrade root (encrypted copy)" --tag-specifications "$(tagspec snapshot encrypted-copy)" \
    --query SnapshotId --output text)"
  aws ec2 wait snapshot-completed --snapshot-ids "$ENC_SNAP"; echo "encrypted snapshot $ENC_SNAP completed"
fi
say "3. new volume"
NEWVOL="$(aws ec2 create-volume --availability-zone "$AZ" --snapshot-id "$ENC_SNAP" --size "$NEW_SIZE_GIB" --volume-type gp3 \
  --encrypted --tag-specifications "$(tagspec volume "root-${NEW_SIZE_GIB}g")" --query VolumeId --output text)"
aws ec2 wait volume-available --volume-ids "$NEWVOL"; echo "volume $NEWVOL available"
say "4. stop"
aws ec2 stop-instances --instance-ids "$INSTANCE_ID" > /dev/null; aws ec2 wait instance-stopped --instance-ids "$INSTANCE_ID"
say "5. type"
aws ec2 modify-instance-attribute --instance-id "$INSTANCE_ID" --instance-type "{\"Value\":\"$TARGET_TYPE\"}"
say "6. swap root volume (old one kept)"
aws ec2 create-tags --resources "$VOL" --tags Key=unavora-role,Value=original-root Key=unavora-instance,Value="$INSTANCE_ID"
aws ec2 detach-volume --volume-id "$VOL" > /dev/null; aws ec2 wait volume-available --volume-ids "$VOL"
aws ec2 attach-volume --volume-id "$NEWVOL" --instance-id "$INSTANCE_ID" --device "$ROOTDEV" > /dev/null
aws ec2 wait volume-in-use --volume-ids "$NEWVOL"
say "7. start"
aws ec2 start-instances --instance-ids "$INSTANCE_ID" > /dev/null
aws ec2 wait instance-status-ok --instance-ids "$INSTANCE_ID"
if [ "$EIP_NOW" = None ]; then
  say "8. Elastic IP"
  ALLOC="$(aws ec2 allocate-address --domain vpc --tag-specifications "$(tagspec elastic-ip production)" --query AllocationId --output text)"
  aws ec2 associate-address --instance-id "$INSTANCE_ID" --allocation-id "$ALLOC" > /dev/null
fi
if [ "$PROFILE_NOW" = None ]; then
  say "9. instance profile"
  aws ec2 associate-iam-instance-profile --instance-id "$INSTANCE_ID" --iam-instance-profile Name="$PROFILE_NAME" > /dev/null \
    || echo "WARNING: could not attach $PROFILE_NAME (create it first: setup-instance-role.sh); attach later — no restart needed"
fi
say "Result"
aws ec2 describe-instances --instance-ids "$INSTANCE_ID" \
  --query 'Reservations[0].Instances[0].{State:State.Name,Type:InstanceType,PublicIp:PublicIpAddress,Profile:IamInstanceProfile.Arn}' --output table
aws ec2 describe-volumes --volume-ids "$NEWVOL" "$VOL" --query 'Volumes[].{Id:VolumeId,GiB:Size,Encrypted:Encrypted,State:State}' --output table
echo "Kept: original volume $VOL (detached), snapshots $SNAP ${ENC_SNAP/#$SNAP/}. Next: Session Manager -> df -h / (expect the new size) -> bootstrap.sh"
