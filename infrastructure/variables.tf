variable "aws_region" {
  description = "AWS region."
  type        = string
  default     = "ap-south-1"
}

variable "project_name" {
  description = "Resource name prefix."
  type        = string
  default     = "bthere"
  validation {
    condition     = can(regex("^[a-z][a-z0-9-]*$", var.project_name)) && length(var.project_name) <= 30
    error_message = "Use 1-30 lowercase letters, numbers or hyphens, starting with a letter."
  }
}

variable "environment" {
  description = "Deployment environment."
  type        = string
  default     = "staging"
  validation {
    condition     = contains(["staging", "production"], var.environment)
    error_message = "Environment must be staging or production."
  }
}

variable "hosted_zone_id" {
  description = "ID of the existing public Route 53 hosted zone for bthere.site."
  type        = string
}

variable "api_domain" {
  description = "API hostname in the existing public hosted zone. Use a separate hostname for each environment."
  type        = string
  default     = "staging-api.bthere.site"
}

variable "waf_rate_limit" {
  description = "Maximum requests per IP in the five-minute WAF evaluation window."
  type        = number
  default     = 2000
  validation {
    condition     = var.waf_rate_limit >= 10 && floor(var.waf_rate_limit) == var.waf_rate_limit
    error_message = "The WAF rate limit must be a whole number of at least 10."
  }
}

variable "application_secret_arn" {
  description = "Secrets Manager ARN containing application environment keys as a JSON object."
  type        = string
}

variable "image_tag" {
  description = "Existing immutable ECR image tag. Push the image before starting the service."
  type        = string
}

variable "enable_autoscaling" {
  description = "Enable ECS autoscaling only after the application and shared workers have been tested."
  type        = bool
  default     = false
}

variable "enable_push_notifications" {
  description = "Inject BOOKING_PUSH_SERVICE_ACCOUNT_JSON from the application secret. Add that key to the secret first, or new tasks cannot start."
  type        = bool
  default     = false
}

variable "enable_genie_payments" {
  description = "Genie Business card checkout: inject BOOKING_GENIE_API_KEY from the application secret. Add that key to the secret first, or new tasks cannot start."
  type        = bool
  default     = false
}

variable "genie_sandbox" {
  description = "Use the Genie sandbox (api.uat.geniebiz.lk). Set false only with the live API key in the secret."
  type        = bool
  default     = true
}

variable "enable_schema_migrations" {
  description = "Run Flyway migrations (V003 onwards) at application startup. Grant the application database user ALTER, CREATE, INDEX, REFERENCES and DROP first (see STAGING_DATABASE_PREPARATION.md), or new tasks cannot start."
  type        = bool
  default     = false
}

variable "autoscaling_max_tasks" {
  description = "Maximum ECS tasks; raise only after validating database capacity and cost."
  type        = number
  default     = 2
  validation {
    condition     = var.autoscaling_max_tasks >= 1 && var.autoscaling_max_tasks <= 10 && floor(var.autoscaling_max_tasks) == var.autoscaling_max_tasks
    error_message = "Set autoscaling_max_tasks to a whole number between 1 and 10."
  }
}

variable "enable_guarded_scale_in" {
  description = "Use a CPU and memory guarded step policy for scale-in; enable only after staging validation."
  type        = bool
  default     = false
}

variable "google_client_id" {
  description = "Optional Google OAuth client ID accepted by the API; leave empty to disable Google sign-in."
  type        = string
  default     = ""
}

variable "ses_from_email" {
  description = "Verified SES sender address in the configured region."
  type        = string
}

variable "ses_identity_arn" {
  description = "ARN of the verified SES identity permitted to send email."
  type        = string
}

variable "cache_auth_token" {
  description = "Valkey AUTH token; supply securely at runtime."
  type        = string
  sensitive   = true
  ephemeral   = true
  validation {
    condition     = can(regex("^[A-Za-z0-9]{32,128}$", var.cache_auth_token))
    error_message = "The cache AUTH token must contain 32-128 ASCII letters and digits."
  }
}

variable "cache_auth_token_version" {
  description = "Increment when deliberately rotating the cache AUTH token."
  type        = number
  default     = 1
  validation {
    condition     = var.cache_auth_token_version >= 1 && floor(var.cache_auth_token_version) == var.cache_auth_token_version
    error_message = "The cache AUTH token version must be a positive integer."
  }
}
