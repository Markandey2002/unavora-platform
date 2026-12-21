#!/usr/bin/env bash
# UNAVORA — READ-ONLY AWS inspection (docs/PRODUCTION_INFRASTRUCTURE_AUDIT.md, docs/AWS_PRODUCTION_COST_OPTIMISATION.md).
#
# Changes NOTHING: every call below is a Describe/List/Get. It does not stop, start, reboot, resize, tag or modify any
# resource, and it does not run commands on the instance (see the Session Manager commands at the end for that).
#
# Easiest place to run it: AWS CloudShell (AWS console, top bar ">_" icon) — uses your console sign-in, no keys on any PC.
#   bash readonly-audit.sh > unavora-aws-audit.txt 2>&1
# Or locally with a read-only profile:  AWS_PROFILE=unavora-readonly bash readonly-audit.sh > unavora-aws-audit.txt 2>&1
#
# Needs: ReadOnlyAccess + AWSBillingReadOnlyAccess (AWS managed policies), or infra/aws/readonly-audit-policy.json.
# Cost: Cost Explorer API calls are billed at US$0.01 each; this script makes 3 of them (≈ US$0.03). Everything else is free.
# Output contains resource ids, sizes and costs — no secrets. Review it before sharing.
set -uo pipefail

INSTANCE_ID="${INSTANCE_ID:-i-0b3e98fe5ca6ab363}"
REGIONS_HINT="${REGIONS_HINT:-ap-southeast-2 ap-south-1}"   # checked first; then every enabled region
section() { printf '\n==================== %s ====================\n' "$*"; }
run() { echo "\$ $*"; "$@" 2>&1 || echo "(not available: see error above)"; }

section "0. Identity (who is running this)"
run aws sts get-caller-identity --query "{Account:Account,Arn:Arn}" --output table

section "1-2. Find instance $INSTANCE_ID and its region"
REGION=""
ALL_REGIONS="$(aws ec2 describe-regions --query 'Regions[].RegionName' --output text 2>/dev/null)"
for r in $REGIONS_HINT $ALL_REGIONS; do
  if aws ec2 describe-instances --region "$r" --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].InstanceId' --output text >/dev/null 2>&1; then
    REGION="$r"; break
  fi
done
if [ -z "$REGION" ]; then echo "Instance $INSTANCE_ID not found in any enabled region (or no permission)."; REGION="${REGIONS_HINT%% *}"; fi
echo "Region: $REGION"

section "3. Instance details, type and RAM"
run aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].{
  State:State.Name, Type:InstanceType, Launched:LaunchTime, AZ:Placement.AvailabilityZone, Arch:Architecture,
  Platform:PlatformDetails, Image:ImageId, PublicIp:PublicIpAddress, PrivateIp:PrivateIpAddress, Vpc:VpcId, Subnet:SubnetId,
  Profile:IamInstanceProfile.Arn, IMDSv2:MetadataOptions.HttpTokens, Lifecycle:InstanceLifecycle,
  SecurityGroups:SecurityGroups[].GroupId, Tags:Tags}' --output json
TYPE="$(aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].InstanceType' --output text 2>/dev/null)"
[ -n "$TYPE" ] && [ "$TYPE" != "None" ] && run aws ec2 describe-instance-types --region "$REGION" --instance-types "$TYPE" \
  --query 'InstanceTypes[0].{Type:InstanceType,vCPU:VCpuInfo.DefaultVCpus,MemoryMiB:MemoryInfo.SizeInMiB,Burstable:BurstablePerformanceSupported,Arch:ProcessorInfo.SupportedArchitectures}' --output table
run aws ec2 describe-image-attribute --region "$REGION" --image-id "$(aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].ImageId' --output text 2>/dev/null)" --attribute description --output text
echo "--- every instance in $REGION (to spot duplicates / forgotten ones)"
run aws ec2 describe-instances --region "$REGION" --query 'Reservations[].Instances[].[InstanceId,State.Name,InstanceType,LaunchTime,Tags[?Key==`Name`]|[0].Value]' --output table

section "4. CPU (CloudWatch, last 14 days). Memory needs the CloudWatch agent — see Session Manager commands below"
START="$(date -u -d '14 days ago' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -v-14d +%Y-%m-%dT%H:%M:%SZ)"; END="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
run aws cloudwatch get-metric-statistics --region "$REGION" --namespace AWS/EC2 --metric-name CPUUtilization \
  --dimensions Name=InstanceId,Value="$INSTANCE_ID" --start-time "$START" --end-time "$END" --period 86400 \
  --statistics Average Maximum --query 'sort_by(Datapoints,&Timestamp)[].[Timestamp,Average,Maximum]' --output table
run aws cloudwatch get-metric-statistics --region "$REGION" --namespace AWS/EC2 --metric-name CPUCreditBalance \
  --dimensions Name=InstanceId,Value="$INSTANCE_ID" --start-time "$START" --end-time "$END" --period 86400 \
  --statistics Minimum --query 'sort_by(Datapoints,&Timestamp)[].[Timestamp,Minimum]' --output table
run aws cloudwatch list-metrics --region "$REGION" --namespace CWAgent --query 'Metrics[].MetricName' --output text

section "5. EBS volumes and snapshots"
run aws ec2 describe-volumes --region "$REGION" --query 'Volumes[].{Id:VolumeId,GiB:Size,Type:VolumeType,Iops:Iops,Encrypted:Encrypted,State:State,AttachedTo:Attachments[0].InstanceId}' --output table
run aws ec2 describe-snapshots --region "$REGION" --owner-ids self --query 'Snapshots[].{Id:SnapshotId,Vol:VolumeId,GiB:VolumeSize,Started:StartTime,Desc:Description}' --output table
run aws dlm get-lifecycle-policies --region "$REGION" --output table

section "6. Systems Manager (is the instance managed? — needed for deployments without SSH)"
run aws ssm describe-instance-information --region "$REGION" --filters Key=InstanceIds,Values="$INSTANCE_ID" \
  --query 'InstanceInformationList[].{Ping:PingStatus,Agent:AgentVersion,Os:PlatformName,OsVersion:PlatformVersion,LastPing:LastPingDateTime}' --output table

section "7. RDS databases (all regions)"
for r in $ALL_REGIONS; do
  out="$(aws rds describe-db-instances --region "$r" --query 'DBInstances[].[DBInstanceIdentifier,Engine,EngineVersion,DBInstanceClass,MultiAZ,PubliclyAccessible,AllocatedStorage,DBInstanceStatus]' --output text 2>/dev/null)"
  [ -n "$out" ] && printf '%s\n%s\n' "[$r]" "$out"
  snaps="$(aws rds describe-db-snapshots --region "$r" --query 'length(DBSnapshots)' --output text 2>/dev/null)"
  [ -n "$snaps" ] && [ "$snaps" != "0" ] && echo "[$r] RDS snapshots: $snaps"
done; echo "(done)"

section "8. ECR repositories and image sizes ($REGION)"
run aws ecr describe-repositories --region "$REGION" --query 'repositories[].{Repo:repositoryName,ImmutableTags:imageTagMutability,ScanOnPush:imageScanningConfiguration.scanOnPush,Created:createdAt}' --output table
for repo in $(aws ecr describe-repositories --region "$REGION" --query 'repositories[].repositoryName' --output text 2>/dev/null); do
  echo "--- $repo"
  aws ecr describe-images --region "$REGION" --repository-name "$repo" \
    --query 'sort_by(imageDetails,&imagePushedAt)[-5:].{Tags:join(`,`,imageTags||[`<untagged>`]),MB:to_string(imageSizeInBytes),Pushed:imagePushedAt}' --output table 2>&1
  aws ecr describe-images --region "$REGION" --repository-name "$repo" --query 'length(imageDetails)' --output text 2>&1 | sed 's/^/images: /'
done

section "9. Elastic IPs and public IPv4 (all regions; every public IPv4 costs ~US\$0.005/hour, attached or not)"
for r in $ALL_REGIONS; do
  eips="$(aws ec2 describe-addresses --region "$r" --query 'Addresses[].[PublicIp,AllocationId,InstanceId,AssociationId]' --output text 2>/dev/null)"
  [ -n "$eips" ] && printf '%s\n%s\n' "[$r] Elastic IPs (InstanceId None = idle, still charged):" "$eips"
  pubs="$(aws ec2 describe-instances --region "$r" --filters Name=instance-state-name,Values=running,stopped --query 'Reservations[].Instances[?PublicIpAddress!=`null`].[InstanceId,PublicIpAddress,State.Name]' --output text 2>/dev/null)"
  [ -n "$pubs" ] && printf '%s\n%s\n' "[$r] instances with a public IPv4:" "$pubs"
  nat="$(aws ec2 describe-nat-gateways --region "$r" --filter Name=state,Values=available --query 'NatGateways[].NatGatewayId' --output text 2>/dev/null)"
  [ -n "$nat" ] && echo "[$r] NAT gateways (≈ US\$33+/month each): $nat"
  lbs="$(aws elbv2 describe-load-balancers --region "$r" --query 'LoadBalancers[].[LoadBalancerName,Type]' --output text 2>/dev/null)"
  [ -n "$lbs" ] && printf '%s\n%s\n' "[$r] load balancers:" "$lbs"
  vpce="$(aws ec2 describe-vpc-endpoints --region "$r" --query 'VpcEndpoints[?VpcEndpointType==`Interface`].[VpcEndpointId,ServiceName]' --output text 2>/dev/null)"
  [ -n "$vpce" ] && printf '%s\n%s\n' "[$r] interface VPC endpoints (≈ US\$7+/month each):" "$vpce"
done; echo "(done)"

section "10. S3 buckets and sizes"
for b in $(aws s3api list-buckets --query 'Buckets[].Name' --output text 2>/dev/null); do
  loc="$(aws s3api get-bucket-location --bucket "$b" --query LocationConstraint --output text 2>/dev/null)"; [ "$loc" = "None" ] && loc=us-east-1
  size="$(aws cloudwatch get-metric-statistics --region "$loc" --namespace AWS/S3 --metric-name BucketSizeBytes \
    --dimensions Name=BucketName,Value="$b" Name=StorageType,Value=StandardStorage --start-time "$(date -u -d '3 days ago' +%Y-%m-%dT%H:%M:%SZ 2>/dev/null)" \
    --end-time "$END" --period 86400 --statistics Average --query 'sort_by(Datapoints,&Timestamp)[-1].Average' --output text 2>/dev/null)"
  enc="$(aws s3api get-bucket-encryption --bucket "$b" --query 'ServerSideEncryptionConfiguration.Rules[0].ApplyServerSideEncryptionByDefault.SSEAlgorithm' --output text 2>/dev/null)"
  pab="$(aws s3api get-public-access-block --bucket "$b" --query 'PublicAccessBlockConfiguration.BlockPublicPolicy' --output text 2>/dev/null)"
  echo "$b  region=$loc  bytes=${size:-unknown}  encryption=${enc:-none}  block-public=${pab:-not set}"
done

section "11. Security groups of the instance (inbound rules)"
for sg in $(aws ec2 describe-instances --region "$REGION" --instance-ids "$INSTANCE_ID" --query 'Reservations[0].Instances[0].SecurityGroups[].GroupId' --output text 2>/dev/null); do
  run aws ec2 describe-security-groups --region "$REGION" --group-ids "$sg" \
    --query 'SecurityGroups[0].IpPermissions[].{Proto:IpProtocol,From:FromPort,To:ToPort,IPv4:join(`,`,IpRanges[].CidrIp),IPv6:join(`,`,Ipv6Ranges[].CidrIpv6),FromSG:join(`,`,UserIdGroupPairs[].GroupId)}' --output table
done

section "IAM: GitHub OIDC provider, UNAVORA roles, instance profile"
run aws iam list-open-id-connect-providers --output table
run aws iam list-roles --query 'Roles[?contains(RoleName,`unavora`) || contains(RoleName,`github`) || contains(RoleName,`GitHub`)].[RoleName,Arn,CreateDate]' --output table

section "SES (sending enabled? sandbox? verified identities) in $REGION and ap-south-1"
for r in $REGION ap-south-1; do
  run aws sesv2 get-account --region "$r" --query '{Region:`'"$r"'`,ProductionAccess:ProductionAccessEnabled,SendingEnabled:SendingEnabled,Max24h:SendQuota.Max24HourSend}' --output table
  run aws sesv2 list-email-identities --region "$r" --query 'EmailIdentities[].[IdentityName,IdentityType,SendingEnabled,VerificationStatus]' --output table
done

section "12. Billing: last 3 full months + this month by service (Cost Explorer, US\$0.01 per call)"
M0="$(date -u +%Y-%m-01)"; M3="$(date -u -d "$M0 -3 months" +%Y-%m-01 2>/dev/null)"; TOMORROW="$(date -u -d tomorrow +%Y-%m-%d 2>/dev/null)"
run aws ce get-cost-and-usage --region us-east-1 --time-period Start="$M3",End="$TOMORROW" --granularity MONTHLY --metrics UnblendedCost \
  --group-by Type=DIMENSION,Key=SERVICE \
  --query 'ResultsByTime[].{Month:TimePeriod.Start,Services:Groups[?to_number(Metrics.UnblendedCost.Amount)>`0.01`].[Keys[0],Metrics.UnblendedCost.Amount]}' --output json
run aws ce get-cost-and-usage --region us-east-1 --time-period Start="$M0",End="$TOMORROW" --granularity MONTHLY --metrics UnblendedCost \
  --group-by Type=DIMENSION,Key=USAGE_TYPE \
  --query 'ResultsByTime[0].Groups[?to_number(Metrics.UnblendedCost.Amount)>`0.01`].[Keys[0],Metrics.UnblendedCost.Amount]' --output table
run aws ce get-cost-forecast --region us-east-1 --time-period Start="$(date -u +%Y-%m-%d)",End="$(date -u -d "$M0 +1 month" +%Y-%m-%d 2>/dev/null)" \
  --metric UNBLENDED_COST --granularity MONTHLY --query 'Total' --output table
run aws budgets describe-budgets --account-id "$(aws sts get-caller-identity --query Account --output text)" \
  --query 'Budgets[].{Name:BudgetName,Limit:BudgetLimit.Amount,Unit:BudgetLimit.Unit,Type:BudgetType}' --output table
run aws freetier get-free-tier-usage --region us-east-1 --query 'freeTierUsages[?actualUsageAmount>`0`].[service,usageType,actualUsageAmount,limit]' --output table

section "Done. Containers / memory / disk on the instance (run YOURSELF in Session Manager or SSH — read-only commands)"
cat <<'EOF'
  sudo docker ps --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}'
  sudo docker stats --no-stream
  free -m; df -h; nproc; uptime
  sudo ss -tlnp
  cat /etc/os-release | head -3
EOF
