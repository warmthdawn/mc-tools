"""Only requests to known provider hosts. Never forward an API key on redirects."""

from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import tempfile
import threading
import time
import urllib.parse
from pathlib import Path

from common import (
    MAX_JAR,
    Problem,
    atomic,
    cache_root,
    canonical,
    file_hash,
    fingerprint,
    require,
)

API = {"mr": "api.modrinth.com", "cf": "api.curseforge.com"}
CDN = {
    "mr": {"cdn.modrinth.com"},
    "cf": {
        "mediafilez.forgecdn.net",
        "edge.forgecdn.net",
        "media.forgecdn.net",
        "mediafiles.forgecdn.net",
    },
}
AGENT = "mcget/0.1 (local Minecraft dependency planner)"
OFFLINE = False
FRESH = False
gate = threading.BoundedSemaphore(5)


def valid_url(url, hosts):
    try:
        parsed = urllib.parse.urlsplit(url)
        ok = (
            parsed.scheme == "https"
            and parsed.netloc in hosts
            and not parsed.fragment
            and not re.search(r"[\s\\\x00-\x1f]", url)
        )
    except (ValueError, TypeError):
        ok = False
    require(ok, "untrusted_download_host", allowed=sorted(hosts))


def fetch(url, out, limit, hosts, headers=None, body=None):
    valid_url(url, hosts)
    host = urllib.parse.urlsplit(url).netloc
    require(not OFFLINE, "cache_miss", host=host)
    # Do not inherit curlrc, accept arbitrary URL schemes, or put API keys in argv.
    payload = b""
    if headers:
        for key, value in headers.items():
            require(all(32 <= ord(c) < 127 for c in value), "invalid_api_key")
            payload += (key + ": " + value + "\n").encode()
    flags = [
        "curl",
        "--disable",
        "--silent",
        "--globoff",
        "--proto",
        "=https",
        "--connect-timeout",
        "12",
        "--max-time",
        "120",
        "--max-filesize",
        str(limit),
        "--user-agent",
        AGENT,
        "--write-out",
        "%{http_code}\n%{redirect_url}",
    ]
    if body is not None:
        flags.extend(["--data-binary", canonical(body).decode()])
    if headers:
        flags.extend(["--header", "@-"])
    with tempfile.TemporaryDirectory(prefix="mcget-") as work:
        name = Path(work) / "response"
        for attempt in range(3):
            target = url
            for _ in range(4):
                try:
                    with gate:
                        proc = subprocess.run(
                            [*flags, "--output", str(name), "--url", target],
                            input=payload,
                            capture_output=True,
                            timeout=130,
                        )
                except FileNotFoundError:
                    raise Problem("curl_required") from None
                except subprocess.TimeoutExpired:
                    raise Problem("network_timeout", host=host) from None
                code, _, location = proc.stdout.decode(errors="replace").partition("\n")
                status = int(code) if code.isdigit() else 0
                if proc.returncode == 63:
                    raise Problem("download_too_large", host=host, limit=limit)
                if proc.returncode:
                    if attempt == 2 or proc.returncode in (5, 6, 60):
                        raise Problem("network_unavailable", host=host, curl=proc.returncode)
                    break
                if status == 200:
                    require(
                        name.is_file() and name.stat().st_size <= limit, "invalid_download", host=host
                    )
                    with name.open("rb") as data:
                        while chunk := data.read(256 * 1024):
                            out.write(chunk)
                    return
                if status in (301, 302, 303, 307, 308) and not headers and location:
                    valid_url(location, hosts)
                    target = location
                    continue
                if status == 429:
                    raise Problem("rate_limited", host=host)
                if status >= 500 and attempt < 2:
                    break
                raise Problem("http_error", host=host, status=status)
            else:
                raise Problem("redirect_limit", host=host)
            time.sleep(0.4 * (attempt + 1))


def api(source, path, *, body=None, **params):
    import io

    url = "https://" + API[source] + ("/v2/" if source == "mr" else "/v1/") + path
    if params:
        url += "?" + urllib.parse.urlencode(sorted(params.items()))
    dest = cache_root() / "metadata" / (fingerprint(url if body is None else [url, body]) + ".json")
    if dest.is_file() and (OFFLINE or (not FRESH and time.time() - dest.stat().st_mtime < 900)):
        try:
            return json.loads(dest.read_bytes())
        except ValueError:
            pass
    headers = {}
    if source == "cf":
        key = os.environ.get("CURSEFORGE_API_KEY") or os.environ.get("CCL_CURSEFORGE_API_KEY")
        require(
            key,
            "curseforge_key_required",
            env="CURSEFORGE_API_KEY",
            alternative="https://console.curseforge.com/",
        )
        headers["x-api-key"] = key
        if body is not None:
            headers["Content-Type"] = "application/json"
    data = io.BytesIO()
    try:
        fetch(url, data, 48 * 1024 * 1024, {API[source]}, headers, body)
    except Problem as err:
        err.detail["request"] = path
        raise
    try:
        value = json.loads(data.getvalue())
    except (ValueError, RecursionError):
        raise Problem("invalid_provider_response", host=API[source]) from None
    atomic(dest, canonical(value))
    return value


def object_path(algo, digest):
    require(
        algo in ("sha512", "sha1")
        and re.fullmatch("[0-9a-f]+", digest)
        and len(digest) == hashlib.new(algo).digest_size * 2,
        "invalid_published_hash",
    )
    return cache_root() / "objects" / algo / digest[:2] / digest


def obtain(item):
    """Return only content matching the published digest and byte count."""
    algo = item["algorithm"]
    digest = item["digest"]
    dest = object_path(algo, digest)
    size = item["size"]
    require(type(size) is int and 0 < size <= MAX_JAR, "invalid_file_size", file=item["file"])
    if dest.is_file() and dest.stat().st_size == size and file_hash(dest, algo) == digest:
        return dest
    require(not OFFLINE, "cache_miss", file=item["file"])
    dest.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    fd, name = tempfile.mkstemp(dir=dest.parent)
    temp = Path(name)
    try:
        with os.fdopen(fd, "wb") as stream:
            fetch(item["url"], stream, size, CDN[item["source"]])
        require(
            temp.stat().st_size == size and file_hash(temp, algo) == digest,
            "integrity_mismatch",
            file=item["file"],
        )
        os.replace(temp, dest)
        return dest
    except Problem as err:
        err.detail["file"] = item["file"]
        raise
    finally:
        temp.unlink(missing_ok=True)
