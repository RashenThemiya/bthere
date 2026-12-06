# Staging start and stop

From the project root in PowerShell, using AWS CLI v2 and the authenticated
`bthere-sunlit` profile, run:

```powershell
powershell -ExecutionPolicy Bypass -File infrastructure/tools/staging-power.ps1 status
powershell -ExecutionPolicy Bypass -File infrastructure/tools/staging-power.ps1 off
powershell -ExecutionPolicy Bypass -File infrastructure/tools/staging-power.ps1 on
```

`off` suspends ECS autoscaling, waits for tasks to stop, and stops the staging
database. `on` starts the database, starts one ECS task, and resumes scaling.
Allow time for database startup and app readiness. Check the printed readiness URL.
The script checks the account and the expected scaling limits. Retry a failed
operation after checking `status`; do not run multiple instances concurrently.
Avoid deploying through GitHub Actions or Terraform while stopping or starting.

ECS and RDS compute are not the whole bill: Redis, the load balancer, RDS storage,
backups, and other services remain provisioned and billable. RDS automatically
restarts after seven days; run `status` and stop it again if necessary. This is a
local control and requires authorized AWS access, not a GitHub Actions button.
The tool does not create or remove any resources, and does not change production.
