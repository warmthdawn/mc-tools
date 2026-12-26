"""Project references retain the source that actually declared each address."""
from __future__ import annotations

import base64
import binascii
import html
import io
import json
import re
import struct
import time
import tomllib
import zipfile
from pathlib import Path
from urllib.parse import quote, unquote, urlsplit

from common import MAX_JAR, Problem, atomic, cache_root, file_hash, fingerprint, label_id, require
from common import network
from get import declarations, providers


def link(rows, kind, url, via, **extra):
    if not isinstance(url, str) or len(url) > 4096 or re.search(r'[\s\\\x00-\x1f]', url):
        return
    try:
        parts = urlsplit(url)
        if parts.scheme not in ("https", "http") or not parts.hostname or parts.username is not None:
            return
    except ValueError:
        return
    row = {"kind": kind, "url": url, "via": via, **extra}
    if row not in rows:
        rows.append(row)


def page(url):
    dest = cache_root() / "metadata" / (fingerprint(url) + ".html")
    if dest.is_file() and (network.OFFLINE or
            (not network.FRESH and time.time() - dest.stat().st_mtime < 900)):
        data = dest.read_bytes()
    else:
        out = io.BytesIO()
        network.fetch(url, out, 4 << 20, {"search.mcmod.cn", "www.mcmod.cn"})
        data = out.getvalue()
        atomic(dest, data)
    return data.decode("utf-8", "replace")


def clean(s):
    return html.unescape(re.sub(r"<[^>]*>", "", s)).strip()


def encyclopedia(query, limit):
    require(0 < len(query.strip()) <= 160 and 1 <= limit <= 30, "invalid_search")
    url = "https://search.mcmod.cn/s?key=" + quote(query, safe="") + "&filter=1"
    body = page(url)
    rows = {}
    pattern = r'<a\b[^>]*href="(?:https:)?//www.mcmod.cn/class/(\d+)\.html"[^>]*>(.*?)</a>'
    for num, title in re.findall(pattern, body, re.S):
        title = clean(title)
        if title and not title.startswith("www.mcmod.cn"):
            rows.setdefault(num, {"spec": "mcmod:" + num, "title": title,
                                  "url": "https://www.mcmod.cn/class/" + num + ".html"})
    require(rows or re.search("没有找到|未搜索到|没有搜索到", body),
            "unrecognized_search_page", url=url)
    return {"source": url, "scope": "first_page", "matches": list(rows.values())[:limit],
            "truncated": len(rows) > limit}


def encyclopedia_project(num):
    url = "https://www.mcmod.cn/class/" + num + ".html"
    body = page(url)
    title = re.search(r"<title>(.*?)</title>", body, re.S)
    require(title and "MC百科" in title[1] and "404" not in title[1],
            "unrecognized_project_page", url=url)
    links = []
    # Only links with the project's own platform icon. Never follow arbitrary external links.
    pattern = (r'<a\b[^>]*href="(?:https:)?//link\.mcmod\.cn/target/([^"]+)"[^>]*>'
               r'\s*<svg\b[^>]*\bcommon-linkicon-([\w-]+)')
    for encoded, kind in re.findall(pattern, body):
        try:
            decoded = base64.b64decode(unquote(encoded), validate=True).decode()
        except (binascii.Error, ValueError):
            continue
        link(links, kind, decoded, url)
    return {"spec": "mcmod:" + num, "url": url, "title": clean(title[1]).split(" - MC百科")[0],
            "links": links, "relation": "listed", "issues": [] if links else ["no_links_parsed"]}


def project(value, limit):
    require(1 <= limit <= 30, "invalid_limit")
    mcmod = re.fullmatch(r"(?:mcmod:(\d+)|https://(?:www\.)?mcmod\.cn/class/(\d+)\.html)", value)
    if mcmod:
        return encyclopedia_project(mcmod[1] or mcmod[2])
    src, name, pin = providers.parse_spec(value)
    meta = providers.identity(src, name)
    spec = meta["key"]
    pid = spec.split(":")[1]
    links = []
    if src == "mr":
        data = network.api("mr", "project/" + label_id(name))
        url = "https://modrinth.com/" + data["project_type"] + "/" + data["slug"]
        title, summary = data["title"], data["description"]
        for field in ("source", "issues", "wiki", "discord"):
            link(links, field, data.get(field + "_url"), url)
        link(links, "changelog", url + "/changelog", url)
    else:
        data = network.api("cf", "mods/" + pid)["data"]
        url = data["links"]["websiteUrl"]
        title, summary = data["name"], data["summary"]
        for field in ("source", "issues", "wiki"):
            link(links, field, data["links"].get(field + "Url"), url)
        link(links, "files", url.rstrip("/") + "/files", url)
    result = {"spec": spec, "url": url, "title": title, "summary": summary[:600],
              "project": meta, "links": links, "relation": "listed"}
    if pin:
        if src == "mr":
            data = network.api(src, "project/" + pid + "/version/" + quote(pin, safe=""))
            require(data["project_id"] == pid and pin in (data["id"], data["version_number"]),
                    "version_project_mismatch")
            changelog, version = data.get("changelog"), data["id"]
            release = url + "/version/" + version
        else:
            require(pin.isdecimal(), "invalid_curseforge_id")
            item = network.api(src, f"mods/{pid}/files/{pin}")["data"]
            require(str(item["modId"]) == pid and str(item["id"]) == pin, "version_project_mismatch")
            changelog = network.api(src, f"mods/{pid}/files/{pin}/changelog")["data"]
            version, release = pin, url.rstrip("/") + "/files/" + pin
        result.update(spec=spec+"@"+version, release=release, changelog=(changelog or "")[:limit*500],
                      truncated=len(changelog or "") > limit*500)
    return result


def hints(path):
    mods, links, issues = [], [], []
    try:
        with zipfile.ZipFile(path) as z:
            names = set(z.namelist())
            for entry in ("META-INF/mods.toml", "META-INF/neoforge.mods.toml",
                          "fabric.mod.json", "quilt.mod.json"):
                if entry not in names:
                    continue
                try:
                    raw = declarations.read_file(z, entry).decode("utf-8-sig")
                    if entry.endswith(".toml"):
                        doc = tomllib.loads(raw)
                        ids = declarations.forge(z, entry, "client")["ids"]
                        link(links, "issues", doc.get("issueTrackerURL"), entry)
                        for m in doc["mods"]:
                            mod_id = m["modId"]
                            mods.append({"modId": mod_id, "version": ids[mod_id],
                                         "name": m.get("displayName"), "via": entry})
                            link(links, "website", m.get("displayURL"), entry, modId=mod_id)
                            link(links, "updates", m.get("updateJSONURL"), entry, modId=mod_id)
                    else:
                        doc = json.loads(raw)
                        m = doc.get("quilt_loader", doc)
                        attrs = m.get("metadata", m)
                        mods.append({"modId": m["id"], "version": m.get("version"),
                                     "name": attrs.get("name"), "via": entry})
                        for kind, url in attrs.get("contact", {}).items():
                            link(links, kind, url, entry)
                except (Problem, KeyError, ValueError, TypeError, AttributeError, RuntimeError):
                    issues.append({"code": "unreadable_metadata", "via": entry})
            for name in sorted(n for n in names if re.fullmatch(
                    r"META-INF/maven/[^/]+/[^/]+/pom\.properties", n))[:32]:
                fields = dict(re.findall(r"(?m)^(groupId|artifactId|version)=(\S+)",
                                         declarations.read_file(z, name).decode(errors="replace")))
                g, a, v = (fields.get(k, "") for k in ("groupId", "artifactId", "version"))
                if all(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.+-]*", p) for p in (g, a, v)):
                    rel = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}-sources.jar"
                    link(links, "sources", "https://repo.maven.apache.org/maven2/"+rel,
                         name, relation="candidate", coordinate=f"{g}:{a}:{v}")
    except (zipfile.BadZipFile, RuntimeError, NotImplementedError):
        raise Problem("invalid_archive", file=str(path)) from None
    return mods, links, issues


def curse_fingerprint(path):
    # The catalog key is not unique. Validate a published digest separately.
    def chunks():
        with path.open("rb") as f:
            while b := f.read(256 * 1024):
                yield b.translate(None, b"\t\r\n ")
    m, mask = 0x5BD1E995, 0xffffffff
    h, tail = 1 ^ sum(map(len, chunks())), b""
    for part in chunks():
        block = tail + part
        end = len(block) & ~3
        for (k,) in struct.iter_unpack("<I", block[:end]):
            k = (k*m) & mask
            h = (h*m ^ (k ^ (k >> 24))*m) & mask
        tail = block[end:]
    if tail:
        h = ((h ^ int.from_bytes(tail, "little")) * m) & mask
    h = ((h ^ (h >> 13))*m) & mask
    return h ^ (h >> 15)


def identify(value, source):
    path = Path(value).expanduser()
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= MAX_JAR,
            "regular_archive_required", file=value)
    def stamp():
        st = path.stat()
        return st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns
    before = stamp()
    mods, links, issues = hints(path)
    sha = file_hash(path)
    if source == "cf":
        fp, sha1 = curse_fingerprint(path), file_hash(path, "sha1")
    require(before == stamp(), "file_changed", file=value)
    matches = []
    result = {"file": str(path), "sha512": sha, "declarations": mods, "links": links,
              "issues": issues, "matches": matches, "relation": "not_queried"}
    if not source:
        return result
    result.update(source=source, relation="no_match")
    if source == "mr":
        try:
            row = network.api("mr", "version_file/" + sha, algorithm="sha512")
        except Problem as exc:
            if exc.detail.get("status") == 404:
                return result
            raise
        require(any(f["hashes"].get("sha512", "").lower() == sha for f in row["files"]),
                "provider_digest_mismatch")
        pid, vid = label_id(row["project_id"]), label_id(row["id"])
        matches.append({"spec": f"mr:{pid}@{vid}", "url": f"https://modrinth.com/version/{vid}",
                        "evidence": "sha512", "relation": "verified"})
    else:
        data = network.api("cf", "fingerprints/432", body={"fingerprints": [fp]})["data"]
        require(data.get("exactMatches") or fp in data.get("unmatchedFingerprints", []),
                "incomplete_fingerprint_response")
        for entry in data["exactMatches"]:
            f = entry["file"]
            require(f["gameId"] == 432 and f["fileFingerprint"] == fp, "wrong_fingerprint")
            digest = next((h["value"].lower() for h in f.get("hashes", []) if h["algo"] == 1), None)
            pid, vid = int(f["modId"]), int(f["id"])
            matches.append({"spec": f"cf:{pid}@{vid}", "url": f"https://www.curseforge.com/projects/{pid}/files/{vid}",
                            "relation": "verified" if digest == sha1 else "candidate",
                            "evidence": "sha1" if digest == sha1 else "digest_mismatch" if digest else "fingerprint"})
    if matches:
        result["relation"] = "verified" if any(m["relation"] == "verified" for m in matches) else "candidate"
    return result
