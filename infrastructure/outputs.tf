output "backend_repository_url" {
  value = aws_ecr_repository.backend.repository_url
}

output "dispatch_queue_url" {
  value = aws_sqs_queue.dispatch.id
}

output "dispatch_queue_arn" {
  value = aws_sqs_queue.dispatch.arn
}

output "dispatch_dead_letter_queue_arn" {
  value = aws_sqs_queue.dispatch_dead_letter.arn
}

output "ecs_cluster_name" {
  value = aws_ecs_cluster.main.name
}

output "ecs_service_name" {
  value = aws_ecs_service.app.name
}

output "load_balancer_dns_name" {
  value = aws_lb.app.dns_name
}

output "uploads_bucket_name" {
  value = aws_s3_bucket.uploads.id
}

output "api_url" {
  value = "https://${var.api_domain}"
}
