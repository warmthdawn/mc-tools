"""Read a local archive and its own links without contacting any provider."""
import re
import tomllib
import zipfile
from pathlib import Path
from urllib.parse import urlsplit

from common import MAX_JAR, Problem, declarations, file_hash, require


def regular(value):
    path = Path(value).expanduser()
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= MAX_JAR,
            "regular_archive_required", file=str(path))
    return path


def stamp(path):
    st = path.stat()
    return st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns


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
                        doc = declarations.local_json(raw, entry, issues)
                        m = doc.get("quilt_loader", doc)
                        attrs = m.get("metadata", m)
                        mods.append({"modId": m["id"], "version": m.get("version"),
                                     "name": attrs.get("name"), "via": entry})
                        for kind, url in attrs.get("contact", {}).items():
                            link(links, kind, url, entry)
                except (Problem, KeyError, ValueError, TypeError, AttributeError, RuntimeError) as exc:
                    issues.append(declarations.metadata_issue(exc, entry))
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


def identify(value):
    path = regular(value)
    before = stamp(path)
    mods, links, issues = hints(path)
    sha = file_hash(path)
    require(before == stamp(path), "file_changed", file=str(path))
    return {"file": str(path), "sha512": sha, "declarations": mods, "links": links, "issues": issues}
