locals {
  resource_prefix = "${var.project_name}-${var.environment}"
}

resource "aws_sqs_queue" "dispatch_dead_letter" {
  name                      = "${local.resource_prefix}-dispatch-dlq"
  message_retention_seconds = 1209600
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "dispatch" {
  name                       = "${local.resource_prefix}-dispatch"
  visibility_timeout_seconds = 120
  message_retention_seconds  = 345600
  sqs_managed_sse_enabled    = true
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dispatch_dead_letter.arn
    maxReceiveCount     = 5
  })
}

resource "aws_sqs_queue_redrive_allow_policy" "dispatch" {
  queue_url = aws_sqs_queue.dispatch_dead_letter.id
  redrive_allow_policy = jsonencode({
    redrivePermission = "byQueue"
    sourceQueueArns   = [aws_sqs_queue.dispatch.arn]
  })
}
