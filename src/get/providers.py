"""Normalize catalog names and candidates. All identifiers here are publication IDs."""

from __future__ import annotations

import json
import re
from functools import lru_cache
from urllib.parse import unquote, urlsplit

from common import network
from common import KINDS, Problem, jar_name, label_id, require

CF_LOADER = {"forge": 1, "fabric": 4, "quilt": 5, "neoforge": 6}
CF_REL = {1: "embedded", 2: "optional", 3: "required", 5: "incompatible", 6: "embedded"}
FOLDERS = {"mod": "mods", "resourcepack": "resourcepacks", "shader": "shaderpacks"}
CF_KIND = {6: "mod", 12: "resourcepack", 6552: "shader"}
CHANNELS = ("release", "beta", "alpha")


def parse_spec(spec):
    if spec.startswith("https://"):
        url = urlsplit(spec)
        parts = [unquote(t) for t in url.path.strip("/").split("/")]
        if (
            url.netloc in {"modrinth.com", "www.modrinth.com"}
            and len(parts) in (2, 4)
            and parts[0] in FOLDERS
            and (len(parts) == 2 or parts[2] == "version")
        ):
            spec = "mr:" + parts[1] + ("@" + parts[3] if len(parts) == 4 else "")
        elif (
            url.netloc in {"www.curseforge.com", "curseforge.com"}
            and parts[:2] in (["minecraft", "mc-mods"], ["minecraft", "texture-packs"], ["minecraft", "shaders"])
            and len(parts) in (3, 5)
            and (len(parts) == 3 or parts[3] == "files")
        ):
            spec = "cf:" + parts[2] + ("@" + parts[4] if len(parts) == 5 else "")
        else:
            raise Problem("unsupported_project_link", link=spec)
    left, sep, version = spec.partition("@")
    source, colon, name = left.partition(":")
    if not colon:
        source, name = "mr", source
    require(source in ("mr", "cf") and name and (not sep or version), "invalid_spec", spec=spec)
    if sep:
        require(
            len(version) <= 180 and not re.search(r"[\x00-\x1f/\\@]", version),
            "invalid_version",
            spec=spec,
        )
    return source, name, version or None


def search(query, target, source="mr", limit=5, kind="mod"):
    require(0 < len(query.strip()) <= 160 and 1 <= limit <= 30, "invalid_search")
    if source == "mr":
        facets = [["project_type:" + kind]]
        if target["mc"]:
            facets.append(["versions:" + target["mc"]])
        if target["loader"] and kind == "mod":
            facets.append(["categories:" + target["loader"]])
        if target["side"] == "server":
            facets.append(["server_side!=unsupported"])
        response = network.api(
            "mr", "search", query=query, limit=limit, facets=json.dumps(facets, separators=(",", ":"))
        )
        return [
            {
                "spec": "mr:" + h["project_id"],
                "slug": h["slug"],
                "title": h["title"],
                "author": h["author"],
                "description": h["description"][:160],
                "url": "https://modrinth.com/" + kind + "/" + h["slug"],
            }
            for h in response["hits"]
        ]
    params = {
        "gameId": 432,
        "classId": next(k for k, v in CF_KIND.items() if v == kind),
        "pageSize": limit,
        "searchFilter": query,
    }
    if target["mc"]:
        params["gameVersion"] = target["mc"]
    if target["loader"] and kind == "mod":
        params["modLoaderType"] = CF_LOADER[target["loader"]]
    response = network.api("cf", "mods/search", **params)
    return [
        {
            "spec": "cf:" + str(h["id"]),
            "slug": h["slug"],
            "title": h["name"],
            "description": h["summary"][:160],
            "url": h["links"]["websiteUrl"],
        }
        for h in response["data"]
    ]


@lru_cache(maxsize=512)
def identity(src, name):
    label_id(name)
    if src == "mr":
        p = network.api("mr", "project/" + name)
        return {
            "key": "mr:" + label_id(p["id"]),
            "slug": p["slug"],
            "kind": p["project_type"],
            "client": p["client_side"],
            "server": p["server_side"],
        }
    if name.isdecimal():
        p = network.api("cf", "mods/" + name)["data"]
    else:
        rows = network.api("cf", "mods/search", gameId=432, slug=name)["data"]
        matches = [row for row in rows if row["slug"] == name]
        require(len(matches) == 1, "unknown_project", name=name)
        p = matches[0]
    require(p["gameId"] == 432, "wrong_game", project=name)
    return {
        "key": "cf:" + str(p["id"]),
        "slug": p["slug"],
        "kind": CF_KIND.get(p["classId"]),
        "client": "unknown",
        "server": "unknown",
    }


def resolve_name(src, name, target):
    try:
        if re.fullmatch(r"[A-Za-z0-9_+.-]{1,128}", name):
            return identity(src, name)
    except Problem as err:
        if err.detail.get("status") != 404 and err.detail["code"] != "unknown_project":
            raise
    # Do not silently substitute an unrelated project for a natural-language phrase.
    raise Problem("choose_project", query=name, choices=search(name, target, src))


def mr_release(version, folder):
    files = [
        f
        for f in version["files"]
        if f["filename"].lower().endswith(KINDS[folder]) and not f.get("file_type")
    ]
    primary = [f for f in files if f["primary"]] or files
    require(
        len(primary) == 1,
        "ambiguous_artifact",
        project=version["project_id"],
        version=version["id"],
        files=[f["filename"] for f in files],
    )
    f = primary[0]
    deps = []
    for d in version["dependencies"]:
        pid = d.get("project_id")
        pinned = d.get("version_id")
        kind = d["dependency_type"]
        if not pid and pinned and kind in ("required", "incompatible"):
            pid = network.api("mr", "version/" + label_id(pinned))["project_id"]
        deps.append(
            {
                "type": kind,
                "key": "mr:" + pid if pid else None,
                "pin": pinned,
                "name": d.get("file_name"),
            }
        )
    return {
        "source": "mr",
        "project": "mr:" + version["project_id"],
        "version": version["id"],
        "number": version["version_number"],
        "channel": version["version_type"],
        "folder": folder,
        "file": jar_name(f["filename"], folder),
        "algorithm": "sha512",
        "digest": f["hashes"]["sha512"],
        "url": f["url"],
        "size": f["size"],
        "deps": deps,
    }


def cf_release(f):
    pid, fid = str(f["modId"]), str(f["id"])
    digest = next((h["value"].lower() for h in f.get("hashes", []) if h["algo"] == 1), None)
    require(digest, "no_published_hash", project="cf:" + pid, version=fid)
    require(
        f.get("downloadUrl") and f.get("isAvailable", True),
        "distribution_unavailable",
        project="cf:" + pid,
        version=fid,
        url="https://www.curseforge.com/projects/" + pid,
    )
    deps = [
        {"type": CF_REL[d["relationType"]], "key": "cf:" + str(d["modId"]), "pin": None}
        for d in f.get("dependencies", [])
        if d["relationType"] in CF_REL
    ]
    return {
        "source": "cf",
        "project": "cf:" + pid,
        "version": fid,
        "number": f["displayName"],
        "channel": CHANNELS[f["releaseType"] - 1],
        "file": f["fileName"],
        "algorithm": "sha1",
        "digest": digest,
        "url": f["downloadUrl"],
        "size": f["fileLength"],
        "deps": deps,
    }


def curse_file(project, fid):
    require(project.isdecimal() and fid.isdecimal(), "invalid_curseforge_id")
    entry = network.api("cf", "mods/" + project + "/files/" + fid)["data"]
    require(str(entry["modId"]) == project and str(entry["id"]) == fid, "unexpected_file_id")
    return cf_release(entry)


def candidates(meta, target):
    src, name = meta["key"].split(":", 1)
    label_id(name)
    kind = meta["kind"]
    require(kind in FOLDERS, "unsupported_project_type", kind=kind, project=meta["key"])
    side = target["side"]
    require(
        meta[side] != "unsupported" and not (kind != "mod" and side == "server"),
        "wrong_side",
        project=meta["key"],
        side=side,
    )
    folder = FOLDERS[kind]
    mc, loader = target["mc"], target["loader"]
    require(mc and (kind != "mod" or loader), "target_required",
            missing=[n for n,v in (("--mc", mc), ("--loader", loader or kind != "mod")) if not v])
    results, problems = [], []
    if src == "mr":
        params = {"game_versions": json.dumps([mc])}
        if kind == "mod":
            params["loaders"] = json.dumps([loader])
        versions = network.api(src, "project/" + name + "/version", **params)
        for v in sorted(versions, key=lambda x: x["date_published"], reverse=True):
            if mc not in v["game_versions"] or (kind == "mod" and loader not in v["loaders"]):
                continue
            require(v["project_id"] == name, "unexpected_project_id")
            try:
                results.append(mr_release(v, folder))
            except Problem as err:
                if err.detail["code"] not in ("ambiguous_artifact", "unsafe_filename"):
                    raise
                problems.append(err.detail)
    else:
        params = {"gameVersion": mc, "pageSize": 50}
        if kind == "mod":
            params["modLoaderType"] = CF_LOADER[loader]
        versions = []
        for index in range(0, 500, 50):
            page = network.api("cf", "mods/" + name + "/files", index=index, **params)
            versions += page["data"]
            if not page["data"] or len(versions) >= page["pagination"]["totalCount"]:
                break
        for v in sorted(versions, key=lambda x: x["fileDate"], reverse=True):
            tags = {t.lower() for t in v["gameVersions"]}
            if mc.lower() not in tags or (kind == "mod" and loader not in tags):
                continue
            require(str(v["modId"]) == name, "unexpected_project_id")
            try:
                item = cf_release(v)
                item.update(folder=folder, file=jar_name(item["file"], folder))
                results.append(item)
            except Problem as err:
                problems.append(err.detail)
    if problems and not results:
        raise Problem(**problems[0])
    return results
