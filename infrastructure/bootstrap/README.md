# Staging Terraform state bootstrap

This separate Terraform root creates the S3 state bucket and the GitHub OIDC provider and roles for the staging Terraform workflow. It enables versioning, SSE-S3 encryption, public access blocking, bucket-owner-enforced ownership and a policy denying insecure transport. The bucket has `prevent_destroy`. The main staging configuration uses S3 lockfiles; see the [S3 backend documentation](https://developer.hashicorp.com/terraform/language/backend/s3).

Creating the bucket is an AWS change and can incur charges. The first bootstrap state is local: keep `bootstrap/terraform.tfstate` and its backup in a secure, backed-up location accessible only to administrators. It is ignored by Git. Losing it makes future management of the bucket harder; it can be recovered by importing its resources, but do not create another bucket in its place. Do not store this bootstrap state in the bucket it manages without a separate recovery plan.

## Before starting

Install Terraform 1.11+ and the AWS CLI. Authenticate to the intended AWS account using an administrative role or IAM Identity Center, and set the same AWS profile for all commands below. Do not use root account access keys or paste credentials into chat, Terraform files, or Git. Use `aws sts get-caller-identity` to confirm the AWS account ID and confirm the region is Mumbai (`ap-south-1`).

The bucket name includes the account ID and region. The credentials need permission to create/configure the bucket and IAM OIDC provider, roles and policies and, later, access the staging state and lock objects. Restrict administrative access using IAM; the bucket's public-access block does not prevent access granted to authorized account principals. If an organization policy or existing bucket conflicts with the plan, resolve that before proceeding. Never use an existing bucket belonging to someone else.

Before creating the roles, follow [the GitHub automation guide](../GITHUB_TERRAFORM_STAGING.md) to determine the exact GitHub OIDC repository subject and whether this account already has a GitHub OIDC provider. Pass `github_repository_subject` and `create_github_oidc_provider` as necessary via a local, ignored `terraform.tfvars`. The default subject uses the legacy repository-name format. GitHub repositories using immutable subject claims need the owner and repository IDs in that value. The apply role only gets state access until an administrator supplies a reviewed `terraform_apply_policy_arn`.

## Create the bucket

From the repository root in PowerShell:

```powershell
aws sts get-caller-identity
terraform -chdir=infrastructure/bootstrap init
terraform -chdir=infrastructure/bootstrap validate
terraform -chdir=infrastructure/bootstrap plan -out=bootstrap.tfplan
```

Review the account and plan. To create the state bucket, apply the reviewed plan:

```powershell
terraform -chdir=infrastructure/bootstrap apply bootstrap.tfplan
terraform -chdir=infrastructure/bootstrap output -raw state_bucket_name
```

The saved plan and bootstrap state are local and ignored by Git. Keep the state and its backup secure; the plan can be removed after applying. Do not destroy this bucket while any environment uses it.

## Connect staging to the bucket

After enabling versioning for the first time, [AWS recommends waiting 15 minutes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/versioning-workflows.html) before writing objects. Wait before initializing the backend or migrating state.

This initializes the S3 backend only; it does not deploy the application infrastructure. Use the same AWS account/profile used for the bucket:

```powershell
$stateBucket = terraform -chdir=infrastructure/bootstrap output -raw state_bucket_name
terraform -chdir=infrastructure init "-backend-config=bucket=$stateBucket"
terraform -chdir=infrastructure validate
```

If there is already an actual local staging state file, back it up securely and use `terraform -chdir=infrastructure init -migrate-state "-backend-config=bucket=$stateBucket"` instead; review Terraform's migration prompt and verify the resulting state before removing any backup. If the backend was already initialized against a different bucket, stop and inspect the existing state before changing it; do not use `-reconfigure` as a substitute for state migration. Terraform state can contain secrets, so never share or commit the backup.

The staging state key is `staging/terraform.tfstate`, with its S3 lockfile alongside it. The current backend is explicitly for staging. Create a separate backend configuration and state for production. All operators working on the same staging infrastructure must use the same bucket and key. The identity running Terraform needs `s3:ListBucket` on the bucket, `s3:GetObject` and `s3:PutObject` on the state object, and `s3:GetObject`, `s3:PutObject`, and `s3:DeleteObject` on its `.tflock` object; see the backend documentation for full details.

The application infrastructure is not ready to apply yet. Complete its image, schema, IAM and secret prerequisites and review the complete plan first; see [the infrastructure README](../README.md).
