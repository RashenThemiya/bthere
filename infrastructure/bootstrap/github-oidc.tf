variable "github_repository_subject" {
  description = "Repository portion of the GitHub OIDC subject. For immutable subjects include owner and repository IDs, e.g. owner@123/repo@456."
  type        = string
  default     = "RashenThemiya@117666538/bthere@1403416726"
  validation {
    condition     = can(regex("^[A-Za-z0-9_.@-]+/[A-Za-z0-9_.@-]+$", var.github_repository_subject))
    error_message = "Use the exact owner/repository portion of the GitHub OIDC subject."
  }
}

variable "create_github_oidc_provider" {
  description = "Set false if this account already has the GitHub OIDC provider."
  type        = bool
  default     = true
}

variable "terraform_apply_policy_arn" {
  description = "Optional ARN of an administrator-reviewed policy permitting Terraform to manage the staging resources. Without it, apply cannot provision infrastructure."
  type        = string
  default     = ""
}

data "aws_partition" "current" {}

resource "aws_iam_openid_connect_provider" "github" {
  count          = var.create_github_oidc_provider ? 1 : 0
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

locals {
  github_oidc_provider_arn = var.create_github_oidc_provider ? aws_iam_openid_connect_provider.github[0].arn : "arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:oidc-provider/token.actions.githubusercontent.com"
  state_object_arn         = "${aws_s3_bucket.state.arn}/staging/terraform.tfstate"
  plan_objects_arn         = "${aws_s3_bucket.state.arn}/staging/plans/*"
}

data "aws_iam_policy_document" "github_trust" {
  for_each = toset(["plan", "apply"])
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [local.github_oidc_provider_arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:${var.github_repository_subject}:environment:terraform-staging-${each.key}"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:ref"
      values   = ["refs/heads/master"]
    }
  }
}

resource "aws_iam_role" "terraform" {
  for_each             = toset(["plan", "apply"])
  name                 = "bthere-staging-terraform-${each.key}"
  assume_role_policy   = data.aws_iam_policy_document.github_trust[each.key].json
  max_session_duration = 14400
}

resource "aws_iam_role_policy_attachment" "terraform_plan_read" {
  role       = aws_iam_role.terraform["plan"].name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/ReadOnlyAccess"
}

# Applying a saved plan also refreshes resources and verifies the running ECS
# image. This grants reads only; write permissions must be scoped separately.
resource "aws_iam_role_policy_attachment" "terraform_apply_read" {
  role       = aws_iam_role.terraform["apply"].name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/ReadOnlyAccess"
}

resource "aws_iam_role_policy_attachment" "terraform_apply_permissions" {
  count      = var.terraform_apply_policy_arn == "" ? 0 : 1
  role       = aws_iam_role.terraform["apply"].name
  policy_arn = var.terraform_apply_policy_arn
}

data "aws_iam_policy_document" "terraform_state_access" {
  for_each = toset(["plan", "apply"])
  statement {
    actions   = ["s3:ListBucket"]
    resources = [aws_s3_bucket.state.arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["staging/terraform.tfstate", "staging/terraform.tfstate.tflock", "staging/plans/*"]
    }
  }
  statement {
    actions   = each.key == "apply" ? ["s3:GetObject", "s3:PutObject"] : ["s3:GetObject"]
    resources = [local.state_object_arn]
  }
  statement {
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
    resources = ["${local.state_object_arn}.tflock"]
  }
  statement {
    actions   = each.key == "plan" ? ["s3:PutObject"] : ["s3:GetObject", "s3:PutObject"]
    resources = [local.plan_objects_arn]
  }
}

resource "aws_iam_role_policy" "terraform_state_access" {
  for_each = toset(["plan", "apply"])
  name     = "staging-state-and-plans"
  role     = aws_iam_role.terraform[each.key].id
  policy   = data.aws_iam_policy_document.terraform_state_access[each.key].json
}

resource "aws_s3_bucket_lifecycle_configuration" "plans" {
  bucket = aws_s3_bucket.state.id
  rule {
    id     = "expire-staging-plans"
    status = "Enabled"
    filter {
      prefix = "staging/plans/"
    }
    expiration {
      days = 1
    }
    noncurrent_version_expiration {
      noncurrent_days = 1
    }
  }
  depends_on = [aws_s3_bucket_versioning.state]
}

output "terraform_plan_role_arn" {
  value = aws_iam_role.terraform["plan"].arn
}

output "terraform_apply_role_arn" {
  value = aws_iam_role.terraform["apply"].arn
}
