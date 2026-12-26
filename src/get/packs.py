"""Pin mod binaries from an existing pack. Never unpack overrides or run pack code."""

from __future__ import annotations

import re
import urllib.parse

from common import network
from common import KINDS, Problem, jar_name, require


def locked(pack_type, data, side, optional=False):
    items, skipped = [], []
    require(len(data["files"]) <= 4096, "too_many_manifest_entries")
    if pack_type == "cf":
        from get.providers import curse_file

        for entry in data["files"]:
            project = str(entry["projectID"])
            file_id = str(entry["fileID"])
            if not entry.get("required", True) and not optional:
                skipped.append({"project": "cf:" + project, "reason": "optional"})
                continue
            item = curse_file(project, file_id)
            if item["file"].lower().endswith(".jar"):
                items.append(item)
            else:
                from get.providers import identity, FOLDERS
                folder = FOLDERS.get(identity("cf", project)["kind"])
                if folder in ("resourcepacks", "shaderpacks") and side == "client":
                    items.append(dict(item, folder=folder))
                else:
                    skipped.append({"file": item["file"], "reason": "other_content"})
    else:
        for entry in data["files"]:
            path = entry["path"]
            folder, _, name = path.partition("/")
            if folder not in KINDS or not name.lower().endswith(KINDS[folder]):
                skipped.append({"file": path, "reason": "other_content"})
                continue
            if side == "server" and folder != "mods":
                skipped.append({"file": path, "reason": "client_content"})
                continue
            name = jar_name(name, folder)
            urls = entry.get("downloads", [])
            url = next((u for u in urls if urllib.parse.urlsplit(u).netloc in network.CDN["mr"]), "")
            ids = re.match(r"^https://cdn\.modrinth\.com/data/([a-zA-Z0-9]+)/versions/([^/?#]+)/", url)
            key = "mr:" + ids[1] if ids else "file:" + name
            flag = (entry.get("env") or {}).get(side, "required")
            if flag == "unsupported" or (flag == "optional" and not optional):
                skipped.append({"file": name, "reason": flag})
                continue
            require(flag in ("required", "optional"), "invalid_environment", file=name)
            require(url and ids, "unsupported_pack_source", file=name)
            network.valid_url(url, network.CDN["mr"])
            items.append(
                {
                    "source": "mr",
                    "project": key,
                    "version": urllib.parse.unquote(ids[2]),
                    "folder": folder,
                    "file": name,
                    "algorithm": "sha512",
                    "digest": entry["hashes"]["sha512"],
                    "url": url,
                    "size": entry["fileSize"],
                }
            )
    require(items, "no_mod_files")
    for item in items:
        item["why"] = ["manifest"]
    return items, skipped


def reference(value):
    """Only use a pinned release page. A URL is never interpreted as a download command."""
    from pathlib import Path

    from common import label_id
    from common.instance import archive

    if not value.startswith("https://"):
        return archive(Path(value).expanduser())
    page = urllib.parse.urlsplit(value)
    parts = [urllib.parse.unquote(t) for t in page.path.strip("/").split("/")]
    if (
        page.netloc in ("modrinth.com", "www.modrinth.com")
        and len(parts) == 4
        and parts[0] == "modpack"
        and parts[2] == "version"
    ):
        project, version = label_id(parts[1]), label_id(parts[3])
        meta = network.api("mr", "project/" + project)
        require(meta["project_type"] == "modpack", "not_a_modpack")
        if re.fullmatch(r"[a-zA-Z0-9]{8}", version):
            row = network.api("mr", "version/" + version)
        else:
            row = network.api(
                "mr", "project/" + project + "/version/" + urllib.parse.quote(version, safe="")
            )
        require(
            row["project_id"] == meta["id"] and version in (row["id"], row["version_number"]),
            "pack_version_mismatch",
        )
        choices = [
            f for f in row["files"] if f["filename"].lower().endswith(".mrpack") and f["primary"]
        ]
        require(len(choices) == 1, "ambiguous_pack_file")
        f = choices[0]
        item = {
            "algorithm": "sha512",
            "digest": f["hashes"]["sha512"],
            "url": f["url"],
            "source": "mr",
            "file": f["filename"],
            "size": f["size"],
        }
    elif (
        page.netloc in ("curseforge.com", "www.curseforge.com")
        and len(parts) == 5
        and parts[:2] == ["minecraft", "modpacks"]
        and parts[3] == "files"
    ):
        from get.providers import curse_file

        slug, fid = label_id(parts[2]), label_id(parts[4])
        hits = network.api("cf", "mods/search", gameId=432, classId=4471, slug=slug)["data"]
        hits = [v for v in hits if v["slug"] == slug]
        require(len(hits) == 1, "unknown_pack", slug=slug)
        item = curse_file(str(hits[0]["id"]), fid)
    else:
        raise Problem("pinned_pack_url_required")
    source, data = archive(network.obtain(item))
    require(item["source"] == source, "pack_format_mismatch")
    return source, data
