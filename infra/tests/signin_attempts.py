import collections, concurrent.futures, http.cookiejar, json, os, random, sys, urllib.error, urllib.request

base, email, password, count, workers = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4]), int(sys.argv[5])
forge = "forge" in sys.argv[6:]


def sign_in(n):
    jar = http.cookiejar.CookieJar()
    web = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
    try:
        web.open(base + "/api/v1/auth/me", timeout=20)
    except urllib.error.HTTPError:
        pass
    headers = {"Content-Type": "application/json", "X-XSRF-TOKEN": next(c.value for c in jar if c.name == "XSRF-TOKEN")}
    if forge:
        fake = ".".join(str(random.randint(1, 250)) for _ in range(4))
        headers |= {"X-Forwarded-For": fake, "X-Real-IP": fake, "Forwarded": f"for={fake}", "True-Client-IP": fake}
    body = json.dumps({"email": email.replace("#", str(n)), "password": password or os.environ["GOOD"]}).encode()
    try:
        return web.open(urllib.request.Request(base + "/api/v1/auth/login", body, headers), timeout=60).status
    except urllib.error.HTTPError as e:
        return e.code


with concurrent.futures.ThreadPoolExecutor(workers) as pool:
    tally = collections.Counter(pool.map(sign_in, range(count)))
print(" ".join(f"{k}x{v}" for k, v in sorted(tally.items())))
