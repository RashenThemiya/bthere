resource "aws_db_subnet_group" "main" {
  name       = "${local.resource_prefix}-db"
  subnet_ids = aws_subnet.data[*].id
}

resource "aws_db_instance" "main" {
  identifier                  = "${local.resource_prefix}-mysql"
  engine                      = "mysql"
  engine_version              = "8.4"
  instance_class              = "db.t4g.micro"
  allocated_storage           = 20
  max_allocated_storage       = 100
  storage_type                = "gp3"
  storage_encrypted           = true
  db_name                     = "jobhub"
  username                    = "jobhubadmin"
  manage_master_user_password = true
  db_subnet_group_name        = aws_db_subnet_group.main.name
  vpc_security_group_ids      = [aws_security_group.database.id]
  publicly_accessible         = false
  multi_az                    = false
  backup_retention_period     = 7
  deletion_protection         = true
  skip_final_snapshot         = false
  final_snapshot_identifier   = "${local.resource_prefix}-mysql-final"
}

resource "aws_elasticache_subnet_group" "main" {
  name       = "${local.resource_prefix}-cache"
  subnet_ids = aws_subnet.data[*].id
}

resource "aws_elasticache_replication_group" "main" {
  replication_group_id       = "${local.resource_prefix}-cache"
  description                = "${local.resource_prefix} encrypted notification cache"
  engine                     = "valkey"
  engine_version             = "7.2"
  node_type                  = "cache.t4g.micro"
  num_cache_clusters         = 1
  port                       = 6379
  subnet_group_name          = aws_elasticache_subnet_group.main.name
  security_group_ids         = [aws_security_group.cache.id]
  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  transit_encryption_mode    = "required"
  auth_token_wo              = var.cache_auth_token
  auth_token_wo_version      = var.cache_auth_token_version
  auth_token_update_strategy = "SET"
}

resource "aws_secretsmanager_secret" "cache_auth" {
  name = "${local.resource_prefix}/cache-auth"
}

resource "aws_secretsmanager_secret_version" "cache_auth" {
  secret_id                = aws_secretsmanager_secret.cache_auth.id
  secret_string_wo         = var.cache_auth_token
  secret_string_wo_version = var.cache_auth_token_version
}

resource "aws_s3_bucket" "uploads" {
  bucket_prefix = "${local.resource_prefix}-uploads-"
}

resource "aws_s3_bucket_public_access_block" "uploads" {
  bucket                  = aws_s3_bucket.uploads.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "uploads" {
  bucket = aws_s3_bucket.uploads.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}
