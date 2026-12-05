"""Exercise the authenticated staging booking monitor without writing test data.

Credentials and bearer tokens stay in process memory; response bodies are not logged.
"""
import concurrent.futures
import json
import os
import statistics
import subprocess
import sys
import time
import urllib.error
import urllib.request
from collections import Counter

BASE = "https://staging-api.bthere.site"
AWS = os.path.join(os.environ["LOCALAPPDATA"], "Programs", "Amazon", "AWSCLIV2", "aws.exe")


def main():
    raw = subprocess.check_output([
        AWS, "secretsmanager", "get-secret-value", "--profile", "bthere-sunlit",
        "--region", "ap-south-1", "--secret-id", "bthere/staging/application",
        "--query", "SecretString", "--output", "text",
    ], stderr=subprocess.DEVNULL)
    secret = json.loads(raw)
    body = json.dumps({"identifier": "superadmin", "password": secret["SUPER_ADMIN_PASSWORD"]}).encode()
    request = urllib.request.Request(BASE + "/api/v1/auth/login", data=body,
                                     headers={"Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(request, timeout=30) as response:
        login = json.load(response)
    token, refresh = login["accessToken"], login["refreshToken"]
    del login
    del raw, secret, body

    def check(_):
        start = time.monotonic()
        request = urllib.request.Request(
            BASE + "/api/v1/admin/booking-monitor/requests?page=0&size=20",
            headers={"Authorization": "Bearer " + token})
        try:
            with urllib.request.urlopen(request, timeout=30) as response:
                response.read()
                status = response.status
        except urllib.error.HTTPError as error:
            status = error.code
        except (OSError, TimeoutError):
            status = "network-error"
        return status, time.monotonic() - start

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as executor:
            results = list(executor.map(check, range(100)))
    finally:
        logout = urllib.request.Request(
            BASE + "/api/v1/auth/logout", data=json.dumps({"refreshToken": refresh}).encode(),
            headers={"Content-Type": "application/json"}, method="POST")
        with urllib.request.urlopen(logout, timeout=30):
            pass
    counts = Counter(str(status) for status, _ in results)
    timings = sorted(seconds for _, seconds in results)
    print(json.dumps({"requests": len(results), "statuses": counts,
                      "median_ms": round(statistics.median(timings) * 1000, 1),
                      "p95_ms": round(timings[94] * 1000, 1)}))
    return 0 if counts == {"200": 100} else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception as error:
        print("Booking read check failed: " + type(error).__name__, file=sys.stderr)
        sys.exit(1)
