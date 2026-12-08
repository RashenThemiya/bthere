data "aws_caller_identity" "current" {}
data "aws_partition" "current" {}

data "aws_iam_policy_document" "ecs_assume" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:${data.aws_partition.current.partition}:ecs:${var.aws_region}:${data.aws_caller_identity.current.account_id}:*"]
    }
  }
}

resource "aws_iam_role" "execution" {
  name               = "${local.resource_prefix}-ecs-execution"
  assume_role_policy = data.aws_iam_policy_document.ecs_assume.json
}

resource "aws_iam_role_policy_attachment" "execution" {
  role       = aws_iam_role.execution.name
  policy_arn = "arn:aws:iam::aws:policy/service-role/AmazonECSTaskExecutionRolePolicy"
}

resource "aws_iam_role_policy" "execution_secrets" {
  role = aws_iam_role.execution.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["secretsmanager:GetSecretValue"]
      Resource = [var.application_secret_arn, aws_secretsmanager_secret.cache_auth.arn]
    }]
  })
}

resource "aws_iam_role" "task" {
  name               = "${local.resource_prefix}-ecs-task"
  assume_role_policy = data.aws_iam_policy_document.ecs_assume.json
}

resource "aws_iam_role_policy" "task_storage" {
  role = aws_iam_role.task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Effect = "Allow", Action = ["s3:ListBucket"], Resource = aws_s3_bucket.uploads.arn },
      { Effect = "Allow", Action = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"], Resource = "${aws_s3_bucket.uploads.arn}/*" }
    ]
  })
}

resource "aws_iam_role_policy" "task_email" {
  role = aws_iam_role.task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect   = "Allow"
      Action   = ["ses:SendEmail"]
      Resource = [var.ses_identity_arn]
    }]
  })
}

resource "aws_cloudwatch_log_group" "app" {
  name              = "/ecs/${local.resource_prefix}"
  retention_in_days = 30
}

resource "aws_lb" "app" {
  name               = "${local.resource_prefix}-alb"
  internal           = false
  load_balancer_type = "application"
  security_groups    = [aws_security_group.alb.id]
  subnets            = aws_subnet.public[*].id
}

resource "aws_lb_target_group" "app" {
  name        = "${local.resource_prefix}-app"
  port        = 8080
  protocol    = "HTTP"
  target_type = "ip"
  vpc_id      = aws_vpc.main.id
  health_check {
    path    = "/actuator/health/readiness"
    matcher = "200"
  }
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.app.arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type = "redirect"
    redirect {
      port        = "443"
      protocol    = "HTTPS"
      status_code = "HTTP_301"
    }
  }
}

resource "aws_lb_listener" "https" {
  load_balancer_arn = aws_lb.app.arn
  port              = 443
  protocol          = "HTTPS"
  certificate_arn   = aws_acm_certificate_validation.api.certificate_arn
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app.arn
  }
}

resource "aws_ecs_cluster" "main" {
  name = "${local.resource_prefix}-cluster"
}

resource "aws_ecs_task_definition" "app" {
  family = "${local.resource_prefix}-app"
  # Keep the last working revision active so an ECS deployment can roll back.
  skip_destroy             = true
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = "1024"
  memory                   = "2048"
  lifecycle {
    create_before_destroy = true
  }
  execution_role_arn = aws_iam_role.execution.arn
  task_role_arn      = aws_iam_role.task.arn
  container_definitions = jsonencode([{
    name         = "app"
    image        = "${aws_ecr_repository.backend.repository_url}:${var.image_tag}"
    essential    = true
    portMappings = [{ containerPort = 8080, protocol = "tcp" }]
    environment = concat([
      { name = "SERVER_PORT", value = "8080" },
      { name = "JPA_DDL_AUTO", value = "validate" },
      { name = "FLYWAY_ENABLED", value = tostring(var.enable_schema_migrations) },
      { name = "APP_PUBLIC_BASE_URL", value = "https://${var.api_domain}" },
      { name = "APP_PUBLIC_SERVICE_ICONS_BASE_URL", value = "https://${var.api_domain}/api/v1/public/service-icons" },
      { name = "AWS_REGION", value = var.aws_region },
      { name = "GOOGLE_CLIENT_ID", value = var.google_client_id },
      { name = "AWS_SES_FROM_EMAIL", value = var.ses_from_email },
      { name = "AWS_S3_BUCKET", value = aws_s3_bucket.uploads.id },
      { name = "REDIS_HOST", value = aws_elasticache_replication_group.main.primary_endpoint_address },
      { name = "REDIS_SSL_ENABLED", value = "true" },
      { name = "NOTIFICATIONS_WS_BROADCAST", value = "redis" }
      ], var.enable_genie_payments ? [
      { name = "BOOKING_GENIE_ENABLED", value = "true" },
      { name = "BOOKING_GENIE_SANDBOX", value = tostring(var.genie_sandbox) },
      { name = "BOOKING_GENIE_WEBHOOK_URL", value = "https://${var.api_domain}/api/v1/payments/genie/webhook" },
      { name = "BOOKING_GENIE_REDIRECT_URL", value = "https://${var.api_domain}/api/v1/payments/genie/return" }
    ] : [])
    secrets = concat(
      [for key in concat(
        ["DB_URL", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET", "OTP_HASH_SECRET", "BOOKING_VERIFICATION_KEY", "SUPER_ADMIN_PASSWORD"],
        # Firebase service-account JSON for push; ECS refuses to start a task if the key is missing from the secret.
        var.enable_push_notifications ? ["BOOKING_PUSH_SERVICE_ACCOUNT_JSON"] : [],
        # Genie Business API key; same rule: add it to the secret before turning this on.
        var.enable_genie_payments ? ["BOOKING_GENIE_API_KEY"] : []
        ) : {
        name      = key
        valueFrom = "${var.application_secret_arn}:${key}::"
      }],
      [{ name = "REDIS_PASSWORD", valueFrom = aws_secretsmanager_secret.cache_auth.arn }]
    )
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.app.name
        awslogs-region        = var.aws_region
        awslogs-stream-prefix = "app"
      }
    }
  }])
}

resource "aws_ecs_service" "app" {
  name            = "${local.resource_prefix}-app"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.app.arn
  # Start only after the schema, credentials, and task permissions are ready.
  desired_count = 0
  launch_type   = "FARGATE"
  # Hibernate initialization on Fargate plus ALB recovery checks can exceed
  # two minutes; allow a cold task to become healthy before ECS replaces it.
  health_check_grace_period_seconds  = 300
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  network_configuration {
    subnets          = aws_subnet.public[*].id
    security_groups  = [aws_security_group.app.id]
    assign_public_ip = true
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.app.arn
    container_name   = "app"
    container_port   = 8080
  }
  depends_on = [aws_lb_listener.https, aws_iam_role_policy_attachment.execution, aws_iam_role_policy.execution_secrets, aws_secretsmanager_secret_version.cache_auth]
  lifecycle { ignore_changes = [desired_count] }
}

resource "aws_appautoscaling_target" "app" {
  count              = var.enable_autoscaling ? 1 : 0
  max_capacity       = var.autoscaling_max_tasks
  min_capacity       = 1
  resource_id        = "service/${aws_ecs_cluster.main.name}/${aws_ecs_service.app.name}"
  scalable_dimension = "ecs:service:DesiredCount"
  service_namespace  = "ecs"
}

resource "aws_appautoscaling_policy" "app" {
  for_each           = var.enable_autoscaling ? { CPU = 60, Memory = 70 } : {}
  name               = "${local.resource_prefix}-${lower(each.key)}"
  policy_type        = "TargetTrackingScaling"
  resource_id        = aws_appautoscaling_target.app[0].resource_id
  scalable_dimension = aws_appautoscaling_target.app[0].scalable_dimension
  service_namespace  = aws_appautoscaling_target.app[0].service_namespace
  target_tracking_scaling_policy_configuration {
    target_value       = each.value
    scale_in_cooldown  = 120
    scale_out_cooldown = 60
    disable_scale_in   = var.enable_guarded_scale_in
    predefined_metric_specification {
      predefined_metric_type = "ECSServiceAverage${each.key}Utilization"
    }
  }
}

# Target tracking remains responsible for scale-out. A separate conservative
# alarm can scale in only after both metrics have been low and at least two
# targets have been healthy for 15 minutes.
resource "aws_appautoscaling_policy" "idle_scale_in" {
  count              = var.enable_autoscaling && var.enable_guarded_scale_in ? 1 : 0
  name               = "${local.resource_prefix}-idle-scale-in"
  policy_type        = "StepScaling"
  resource_id        = aws_appautoscaling_target.app[0].resource_id
  scalable_dimension = aws_appautoscaling_target.app[0].scalable_dimension
  service_namespace  = aws_appautoscaling_target.app[0].service_namespace

  lifecycle {
    precondition {
      condition     = var.autoscaling_max_tasks == 2
      error_message = "Guarded scale-in is validated only for a service with at most two tasks."
    }
  }

  step_scaling_policy_configuration {
    adjustment_type         = "ChangeInCapacity"
    cooldown                = 300
    metric_aggregation_type = "Average"
    step_adjustment {
      metric_interval_lower_bound = 0
      scaling_adjustment          = -1
    }
  }
}

resource "aws_cloudwatch_metric_alarm" "idle_scale_in" {
  count               = var.enable_autoscaling && var.enable_guarded_scale_in ? 1 : 0
  alarm_name          = "${local.resource_prefix}-idle-scale-in"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 15
  datapoints_to_alarm = 15
  threshold           = 1
  treat_missing_data  = "missing"
  alarm_actions       = [aws_appautoscaling_policy.idle_scale_in[0].arn]

  metric_query {
    id          = "m1"
    return_data = false
    metric {
      namespace   = "AWS/ECS"
      metric_name = "CPUUtilization"
      period      = 60
      stat        = "Average"
      dimensions = {
        ClusterName = aws_ecs_cluster.main.name
        ServiceName = aws_ecs_service.app.name
      }
    }
  }
  metric_query {
    id          = "m2"
    return_data = false
    metric {
      namespace   = "AWS/ECS"
      metric_name = "MemoryUtilization"
      period      = 60
      stat        = "Average"
      dimensions = {
        ClusterName = aws_ecs_cluster.main.name
        ServiceName = aws_ecs_service.app.name
      }
    }
  }
  metric_query {
    id          = "m3"
    return_data = false
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HealthyHostCount"
      period      = 60
      stat        = "Minimum"
      dimensions = {
        LoadBalancer = aws_lb.app.arn_suffix
        TargetGroup  = aws_lb_target_group.app.arn_suffix
      }
    }
  }
  metric_query {
    id          = "e1"
    label       = "Low CPU and memory with two healthy targets"
    expression  = "IF(m1, IF(m2, IF(m3 >= 2, IF((m1 < 20) AND (m2 < 40), 1, 0), 0)))"
    return_data = true
  }
}
