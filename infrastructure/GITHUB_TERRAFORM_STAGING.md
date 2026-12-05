# GitHub Actions Terraform staging

> **Deployment update, 2026-12-05:** The first staging infrastructure deployment was applied manually using a reviewed saved plan. The GitHub Terraform workflow and apply role described here still require the remaining setup and an end-to-end test; the manual deployment did not make GitHub apply or ECS deployment automatic. See [the deployment status](STAGING_DEPLOYMENT_STATUS.md).

This is an initial automation foundation. The state bucket, staging ECR repository, GitHub OIDC provider and plan/apply roles have been bootstrapped in the Sunlit Servers AWS account, and GitHub environments and core repository variables have been configured. The `bthere.site` SES identity is verified in Mumbai, but the account remains in the SES sandbox. A separate temporary GitHub role successfully tested OIDC; the actual plan/apply roles and workflow have not yet been tested end to end. Do not apply the application infrastructure until the image, database schema, IAM and secrets described in [the infrastructure README](README.md) are ready and its plan has been reviewed.

The workflow is manual and runs from `master`. It uses separate GitHub environments and AWS OIDC roles for plan and apply; the AWS trust policies also restrict the Git ref to `master`. The plan, its detailed text and apply logs are stored in the private state bucket, not GitHub artifacts or logs. The run summary contains only action counts and the private S3 location. The apply job verifies the saved plan checksum and applies that exact plan after GitHub environment approval. Plans in `staging/plans/` expire via S3 lifecycle; do not leave an approval pending beyond a day. S3 lifecycle expiration is asynchronous and versioned objects may persist longer.

Terraform state and saved plans can contain sensitive data. Restrict access to the state bucket and workflow configuration. The plan role has AWS `ReadOnlyAccess`, which permits broad account-wide reads in addition to its narrowly scoped state and plan writes. The apply role's AWS resource permissions must be reviewed and scoped to the intended staging account; the bootstrap does not attach administrator permissions. Protect the `master` branch and the workflow files from unreviewed changes, since code running in trusted environments can access these roles and the cache token.

## One-time AWS bootstrap

1. Authenticate to the intended AWS account using the AWS CLI. Follow [the state bootstrap guide](bootstrap/README.md) to review and apply the bootstrap Terraform root, and keep its **local** state backed up securely. This creates the bucket, separate plan/apply roles, and (by default) a GitHub OIDC provider. If the account already has that provider, set `create_github_oidc_provider = false` in the ignored `infrastructure/bootstrap/terraform.tfvars` and verify it supports the `sts.amazonaws.com` audience. Do not create a duplicate provider.
2. Verify the exact GitHub OIDC subject for this repository. The bootstrap defaults to the verified immutable repository subject `RashenThemiya@117666538/bthere@1403416726`. [GitHub uses immutable owner/repository IDs in subjects for newer repositories or repositories that opt in](https://docs.github.com/en/actions/reference/security/oidc). If the repository is transferred, replaced, or uses a custom subject template, adapt the trust policy and set `github_repository_subject` as appropriate in the ignored bootstrap `terraform.tfvars`. A mismatch prevents role assumption; do not replace the exact subject with a wildcard.
3. An AWS administrator must create or select a least-privilege managed IAM policy for the staging Terraform resources and supply its ARN as `terraform_apply_policy_arn` to the bootstrap, then review and apply that bootstrap change. Without it, the role has read-only AWS access plus access to staging state, locking and private plan objects, and **cannot create or change infrastructure resources**. The policy must cover the services, ECS task-role management and narrowly scoped `iam:PassRole` required by the actual reviewed plan. Refine it using CloudTrail/IAM Access Analyzer. Do not attach unrestricted administrator access as a shortcut.
4. Run `terraform -chdir=infrastructure/bootstrap output` to obtain the bucket name and plan/apply role ARNs. Use `aws sts get-caller-identity` to obtain and verify the account ID. Wait [15 minutes after first enabling S3 versioning](https://docs.aws.amazon.com/AmazonS3/latest/userguide/versioning-workflows.html) before writing objects.

## GitHub configuration

Commit and push the Terraform code, lock files and workflow to the repository's protected `master` branch. Never commit the bootstrap local state, saved plans, cache token or AWS credentials.

The environments `terraform-staging-plan` and `terraform-staging-apply` have been configured for the `master` branch, with a required reviewer and administrator bypass disabled for apply. Self-review remains enabled because the repository currently has only one configured reviewer; this is not independent review. Add a separate trusted reviewer and prevent self-review when available. The workflow checks that required reviewers and branch policies exist before it permits a requested apply, but GitHub must enforce them. Protect workflow and Terraform changes on `master` using branch rules and trusted reviewers; branch protection has not yet been configured.

GitHub's environment and required-reviewer features depend on the repository visibility and GitHub plan. In particular required reviewers may not be available for a private repository on the current plan; see [GitHub's availability documentation](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments). In that case do not remove the workflow check: use a supported GitHub plan or another reviewed deployment system.

Add these **repository variables** under Settings → Secrets and variables → Actions → Variables (not environment variables, so both jobs receive the same values):

| Variable | Value |
| --- | --- |
| `TF_AWS_ACCOUNT_ID` | Intended 12-digit AWS account ID |
| `TF_STATE_BUCKET` | Bootstrap `state_bucket_name` output |
| `TF_PLAN_ROLE_ARN` | Bootstrap `terraform_plan_role_arn` output |
| `TF_APPLY_ROLE_ARN` | Bootstrap `terraform_apply_role_arn` output |
| `TF_HOSTED_ZONE_ID` | Existing authoritative public zone ID, provided for Sunlit Servers as `Z0671383GZ1EQ1KA37PE`; verify its domain, account, and delegation |
| `TF_APPLICATION_SECRET_ARN` | ARN of the application JSON secret in Secrets Manager |
| `TF_IMAGE_TAG` | Existing immutable ECR image tag, coordinated with ECS deployments |
| `TF_GOOGLE_CLIENT_ID` | Optional Google OAuth client ID; leave unset to disable Google sign-in |
| `TF_SES_FROM_EMAIL` | Verified SES sender address |
| `TF_SES_IDENTITY_ARN` | Verified SES identity ARN in Mumbai |

Add the repository **secret** `TF_CACHE_AUTH_TOKEN`: 32–128 randomly generated ASCII letters and digits. It must remain the same between plan and apply; the workflow compares a SHA-256 fingerprint and rejects a changed token. Do not share it in chat or commit it. Changing it later is a planned cache credential rotation and requires the version and task replacement steps in the infrastructure README. Do not store long-lived AWS access keys in GitHub.

## Running and reviewing

1. Open GitHub Actions → **Terraform staging** → **Run workflow**, select `master`, and leave `apply_changes` unchecked to plan only. Verify the plan succeeds.
2. The workflow summary shows counts and the S3 URI of the full readable plan. An authorized AWS administrator should open/download that private `.txt` object and review all resource changes, deletions and costs. Do not paste the plan into a public issue or log.
3. When ready to apply, start a **new run** with `apply_changes` checked. Review the full plan produced by that run in S3; only then approve its waiting `terraform-staging-apply` deployment. GitHub environment reviewers approve the job, not an earlier run. The workflow checks the stored binary plan's SHA-256 before applying it. Terraform will reject a stale saved plan if the state changed.
4. On failure, the run log gives the private S3 path for the detailed error. Treat that file as sensitive. Because the cache token is ephemeral, the same repository secret is supplied to both plan and apply; it is not saved in the plan or Terraform state.

The apply role also has AWS-managed `ReadOnlyAccess`, which grants broad account-wide reads for refresh and image verification. This does not grant infrastructure write access. The separate ECS deploy role is defined in `bootstrap/github-ecs-deploy.tf` and trusts only this repository's `staging` environment and `master` branch. Its permissions are limited to the staging ECR repository, ECS service and task family; `iam:PassRole` is limited to the staging task and execution roles. Set `AWS_DEPLOY_ROLE_ARN` to the bootstrap output `github_ecs_staging_role_arn`. Coordinate `TF_IMAGE_TAG` with the deployed commit so Terraform does not roll back the ECS task definition.

Both staging workflows are manually triggered and share a concurrency group. The Terraform workflow checks that `TF_IMAGE_TAG` matches the image in the current staging ECS service both before planning and immediately before applying, and fails if the value changes after planning. After a successful ECS deployment, update `TF_IMAGE_TAG` to its commit tag before running Terraform. The guard cannot prevent changes made outside these workflows, so review every saved plan and coordinate any manual deployments.
