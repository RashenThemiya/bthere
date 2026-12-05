# Staging cost review: Mumbai

This is a **partial estimate**, not a quote or a complete monthly bill. It assumes the infrastructure is provisioned in `ap-south-1`, on-demand public pricing, 730 hours/month, no discounts, and the resource sizes currently in Terraform. Pricing was read on 2026-12-05 from the public AWS regional Price List files linked below; prices and account credits can change. The 0-task row applies after provisioning even while the application is not running.

| Component | Rate used | Estimated USD/month |
| --- | --- | ---: |
| RDS MySQL, one `db.t4g.micro`, Single-AZ | $0.021/hour | $15.33 |
| RDS GP3 provisioned storage | 20 GB × $0.131/GB-month | $2.62 |
| ElastiCache, one `cache.t4g.micro`, Valkey | $0.016/hour | $11.68 |
| Application Load Balancer, hours only | $0.0239/hour | $17.45 |
| **Partial subtotal, zero ECS tasks** | Components above | **$47.08** |
| One continuously running Linux x86 Fargate task | 1 vCPU × $0.04256/hour + 2 GiB × $0.004655/hour | $37.87 |
| **Partial subtotal, one task** | Above plus one task | **$84.94** |

**The actual bill will be higher than these subtotals before credits if excluded services are used.** They exclude ALB capacity units, public IPv4 addresses, WAF web ACL/rules/requests, Route 53 hosted zones and DNS queries, Secrets Manager secrets and API calls, ECR storage, S3, CloudWatch, SQS, SES, RDS backups beyond included allowances, RDS burstable CPU charges, data transfer, taxes, and any other account usage. The configured task receives a public IPv4 address; a Mumbai in-use public IPv4 address is $0.005/hour, or $3.65 for one address at 730 hours, subject to actual usage. Public load balancer addresses can add charges too. Autoscaling and rolling deployments can temporarily or continuously run multiple tasks. The database can grow from 20 GB to 100 GB, increasing storage cost.

AWS account credits and Free Tier eligibility were not verified, so no credit is assumed. Check the account's billing settings and use the [AWS Pricing Calculator](https://calculator.aws/) with expected traffic, storage, availability, and growth before approving a deployment.

Regional public price files used: [RDS](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonRDS/current/ap-south-1/index.json), [ElastiCache](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonElastiCache/current/ap-south-1/index.json), [ECS/Fargate](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonECS/current/ap-south-1/index.json), [Elastic Load Balancing](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AWSELB/current/ap-south-1/index.json), and [VPC public IPv4](https://pricing.us-east-1.amazonaws.com/offers/v1.0/aws/AmazonVPC/current/ap-south-1/index.json). See also the service pricing pages for [RDS](https://aws.amazon.com/rds/mysql/pricing/), [Fargate](https://aws.amazon.com/fargate/pricing/) and [load balancing](https://aws.amazon.com/elasticloadbalancing/pricing/).
