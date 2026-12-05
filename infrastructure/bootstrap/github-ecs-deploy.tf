# GitHub can deploy only the staging service and pass only its two task roles.
data "aws_iam_policy_document" "github_ecs_staging_trust" {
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
      values   = ["repo:${var.github_repository_subject}:environment:staging"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:ref"
      values   = ["refs/heads/master"]
    }
  }
}

resource "aws_iam_role" "github_ecs_staging" {
  name               = "bthere-staging-github-ecs-deploy"
  assume_role_policy = data.aws_iam_policy_document.github_ecs_staging_trust.json
}

data "aws_iam_policy_document" "github_ecs_staging" {
  statement {
    sid       = "RegistryLogin"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid = "StagingImage"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:CompleteLayerUpload",
      "ecr:DescribeImages",
      "ecr:InitiateLayerUpload",
      "ecr:PutImage",
      "ecr:UploadLayerPart"
    ]
    resources = ["arn:${data.aws_partition.current.partition}:ecr:${var.aws_region}:${data.aws_caller_identity.current.account_id}:repository/bthere-staging-backend"]
  }
  statement {
    sid = "StagingTaskDefinitions"
    actions = [
      "ecs:RegisterTaskDefinition",
      "ecs:TagResource"
    ]
    resources = ["arn:${data.aws_partition.current.partition}:ecs:${var.aws_region}:${data.aws_caller_identity.current.account_id}:task-definition/bthere-staging-app:*"]
  }
  # ECS does not support resource-level permissions for DescribeTaskDefinition.
  statement {
    sid       = "DescribeTaskDefinitionsInRegion"
    actions   = ["ecs:DescribeTaskDefinition"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestedRegion"
      values   = [var.aws_region]
    }
  }
  statement {
    sid       = "StagingService"
    actions   = ["ecs:DescribeServices", "ecs:UpdateService"]
    resources = ["arn:${data.aws_partition.current.partition}:ecs:${var.aws_region}:${data.aws_caller_identity.current.account_id}:service/bthere-staging-cluster/bthere-staging-app"]
  }
  statement {
    sid     = "PassOnlyStagingTaskRoles"
    actions = ["iam:PassRole"]
    resources = [
      "arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:role/bthere-staging-ecs-execution",
      "arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:role/bthere-staging-ecs-task"
    ]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_role_policy" "github_ecs_staging" {
  name   = "bthere-staging-ecr-ecs-deploy"
  role   = aws_iam_role.github_ecs_staging.id
  policy = data.aws_iam_policy_document.github_ecs_staging.json
}

output "github_ecs_staging_role_arn" {
  value = aws_iam_role.github_ecs_staging.arn
}
