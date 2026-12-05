# Disposable local integration test. Uses only temporary credentials and a
# self-signed test certificate; it never connects to AWS or a host database.
param([string]$MigrationImage = 'bthere-staging-migration:alpine-final')
$ErrorActionPreference = 'Continue'
$testId = [guid]::NewGuid().ToString('N').Substring(0, 12)
$network = "bthere-init-test-$testId"
$container = "bthere-init-mysql-$testId"
$testDir = Join-Path $env:TEMP "bthere-init-tls-$testId"
$testHost = 'bthere-staging-mysql.local.ap-south-1.rds.amazonaws.com'
$rootPassword = 'DisposableRootPass123456789'
$adminPassword = 'DisposableAdminPass123456789'
$appPassword = 'DisposableAppPass0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ'
$createdNetwork = $false
$createdContainer = $false
New-Item -ItemType Directory -Path $testDir | Out-Null
try {
    docker run --rm --mount "type=bind,source=$testDir,target=/certs" --entrypoint openssl mysql:8 req -x509 -newkey rsa:2048 -nodes -keyout /certs/server-key.pem -out /certs/server-cert.pem -days 1 -subj "/CN=$testHost" -addext "subjectAltName=DNS:$testHost" 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to create disposable server certificate.' }
    docker run --rm --mount "type=bind,source=$testDir,target=/certs" --entrypoint openssl mysql:8 req -x509 -newkey rsa:2048 -nodes -keyout /certs/wrong-key.pem -out /certs/wrong-cert.pem -days 1 -subj '/CN=Wrong Test CA' 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Unable to create negative-test certificate.' }
    # The disposable server runs as mysql rather than root. This test key is
    # deliberately non-secret and exists only in the isolated test fixture.
    docker run --rm --mount "type=bind,source=$testDir,target=/certs" --entrypoint chmod mysql:8 644 /certs/server-key.pem
    if ($LASTEXITCODE -ne 0) { throw 'Could not make the test key readable to the database.' }

    docker network create $network | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not create isolated test network.' }
    $createdNetwork = $true
    docker run -d --name $container --network $network --network-alias $testHost --mount "type=bind,source=$testDir,target=/certs,readonly" -e "MYSQL_ROOT_PASSWORD=$rootPassword" -e MYSQL_DATABASE=jobhub mysql:8 --ssl-ca=/certs/server-cert.pem --ssl-cert=/certs/server-cert.pem --ssl-key=/certs/server-key.pem | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not start disposable database.' }
    $createdContainer = $true
    $ready = $false
    for ($i = 0; $i -lt 60; $i++) {
        docker exec -e "MYSQL_PWD=$rootPassword" $container mysql -u root --execute='SELECT 1' *> $null
        if ($LASTEXITCODE -eq 0) { $ready = $true; break }
        Start-Sleep -Seconds 2
    }
    if (-not $ready) { throw 'Disposable database did not become ready.' }
    $setup = "CREATE USER 'jobhubadmin'@'%' IDENTIFIED BY '$adminPassword'; GRANT ALL PRIVILEGES ON *.* TO 'jobhubadmin'@'%' WITH GRANT OPTION;"
    docker exec -e "MYSQL_PWD=$rootPassword" $container mysql -u root -e $setup
    if ($LASTEXITCODE -ne 0) { throw 'Could not set up disposable admin.' }

    $ErrorActionPreference = 'Continue'
    $wrongCA = docker run --rm --network $network --mount "type=bind,source=$testDir,target=/certs,readonly" -e "DB_HOST=$testHost" -e "DB_ADMIN_PASSWORD=$adminPassword" -e "APP_DB_PASSWORD=$appPassword" -e DB_SSL_CA=/certs/wrong-cert.pem $MigrationImage 2>&1 | Out-String
    $wrongCAExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($wrongCAExit -eq 0 -or $wrongCA -notmatch 'Could not verify the staging database using TLS') { throw 'Wrong-CA test did not fail for the expected reason.' }
    Write-Output 'Wrong CA rejected during database TLS verification.'

    docker run --rm --network $network --mount "type=bind,source=$testDir,target=/certs,readonly" -e "DB_HOST=$testHost" -e "DB_ADMIN_PASSWORD=$adminPassword" -e "APP_DB_PASSWORD=$appPassword" -e DB_SSL_CA=/certs/server-cert.pem $MigrationImage
    if ($LASTEXITCODE -ne 0) { throw 'Migration test failed.' }

    $ErrorActionPreference = 'Continue'
    $rerun = docker run --rm --network $network --mount "type=bind,source=$testDir,target=/certs,readonly" -e "DB_HOST=$testHost" -e "DB_ADMIN_PASSWORD=$adminPassword" -e "APP_DB_PASSWORD=$appPassword" -e DB_SSL_CA=/certs/server-cert.pem $MigrationImage 2>&1 | Out-String
    $rerunExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($rerunExit -eq 0 -or $rerun -notmatch 'Refusing to initialize a non-empty database') { throw 'Non-empty database guard did not reject the rerun.' }
    Write-Output 'Rerun correctly rejected.'

    $ErrorActionPreference = 'Continue'
    docker run --rm --network $network --mount "type=bind,source=$testDir,target=/certs,readonly" -e "MYSQL_PWD=$appPassword" --entrypoint mysql mysql:8 --protocol=TCP --host=$testHost --user=bthere_app --ssl-mode=VERIFY_IDENTITY --ssl-ca=/certs/server-cert.pem jobhub -e 'CREATE TABLE should_not_exist (id int)' *> $null
    $ddlExit = $LASTEXITCODE
    $ErrorActionPreference = 'Stop'
    if ($ddlExit -eq 0) { throw 'Application user unexpectedly has DDL privileges.' }
    Write-Output 'Application user DDL privilege correctly rejected.'
} finally {
    $ErrorActionPreference = 'Continue'
    if ($createdContainer) { docker rm -f $container 2>$null | Out-Null }
    if ($createdNetwork) { docker network rm $network 2>$null | Out-Null }
    Write-Output "Disposable test certificates are in $testDir."
}
