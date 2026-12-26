"""Surgical edits to server.properties with Java .properties escape/continuation rules."""

from __future__ import annotations

import codecs
import os
import re
import tempfile
from pathlib import Path

from common import require
from env.jvm import PRIVATE

MAX_SIZE = 2 * 1024 * 1024
INTS = {
    "server-port": (1, 65535),
    "max-players": (1, 2147483647),
    "view-distance": (2, 32),
    "simulation-distance": (2, 32),
    "spawn-protection": (0, 2147483647),
    "player-idle-timeout": (0, 2147483647),
    "max-tick-time": (-1, 9223372036854775807),
    "rate-limit": (0, 2147483647),
    "network-compression-threshold": (-1, 2147483647),
}
ENUMS = {
    "difficulty": ("peaceful", "easy", "normal", "hard"),
    "gamemode": ("survival", "creative", "adventure", "spectator"),
}
BOOL = (
    "allow-flight",
    "allow-nether",
    "enable-command-block",
    "enable-status",
    "enforce-whitelist",
    "force-gamemode",
    "generate-structures",
    "hardcore",
    "online-mode",
    "pvp",
    "spawn-animals",
    "spawn-monsters",
    "spawn-npcs",
    "white-list",
    "enforce-secure-profile",
    "sync-chunk-writes",
    "hide-online-players",
    "allowlist",
    "log-ips",
)
EDITABLE = (
    set(INTS) | set(ENUMS) | set(BOOL) | {"motd", "server-ip", "level-name", "level-seed", "level-type"}
)
SUMMARY = (
    "server-ip",
    "server-port",
    "level-name",
    "motd",
    "max-players",
    "gamemode",
    "difficulty",
    "view-distance",
    "simulation-distance",
    "online-mode",
    "white-list",
    "enable-rcon",
    "enable-query",
)


def decode(text):
    def unescape(m):
        value = m[1]
        if value.startswith("u"):
            require(len(value) == 5, "invalid_property_escape")
            return chr(int(value[1:], 16))
        return {"r": "\r", "n": "\n", "f": "\f", "t": "\t"}.get(value, value)

    return (
        re.sub(r"\\(u[0-9a-fA-F]{4}|.)", unescape, text)
        .encode("utf-16-le", "surrogatepass")
        .decode("utf-16-le", "replace")
    )


def encode(value):
    chars = []
    for i, c in enumerate(value):
        if c == "\\":
            chars.append("\\\\")
        elif i == 0 and c == " ":
            chars.append("\\ ")
        elif ord(c) < 32 or ord(c) > 126:
            data = c.encode("utf-16-be")
            chars.extend("\\u" + data[n : n + 2].hex() for n in range(0, len(data), 2))
        else:
            chars.append(c)
    return "".join(chars)


def parse(raw):
    text = raw.removeprefix(codecs.BOM_UTF8).decode("utf-8", "surrogateescape")
    lines = re.findall(r"[^\r\n]*(?:\r\n|[\r\n]|$)", text)
    entries = {}
    i = 0
    while i < len(lines):
        start = i
        line = lines[i].rstrip("\r\n").lstrip(" \t\f")
        i += 1
        if not line or line.startswith(("#", "!")):
            continue
        while (len(line) - len(line.rstrip("\\"))) % 2 and i < len(lines):
            line = line[:-1] + lines[i].rstrip("\r\n").lstrip(" \t\f")
            i += 1
        match = re.match(r"((?:\\.|[^=: \t\f\\])*)[ \t\f]*[=:]?[ \t\f]*(.*)$", line)
        if not match:
            continue
        key = decode(match[1])
        entries[key] = (decode(match[2]), start, i)
    return lines, entries


def read(path):
    require(not path.is_symlink(), "symlink_configuration", file=path.name)
    if not path.exists():
        return b""
    require(path.is_file() and path.stat().st_size <= MAX_SIZE, "invalid_configuration", file=path.name)
    return path.read_bytes()


def values(path):
    return {k: v[0] for k, v in parse(read(path))[1].items()}


def accepted(root):
    return values(root / "eula.txt").get("eula", "").lower() == "true"


def world_name(value):
    require(
        0 < len(value) <= 180
        and value.strip() not in (".", "..", "")
        and not re.search(r"[/\\:\x00-\x1f]", value),
        "invalid_world_name",
    )
    return value


def validate(key, value):
    require(
        key in EDITABLE and not PRIVATE.search(key),
        "unsupported_property",
        key=key,
        allowed=sorted(EDITABLE),
    )
    require(
        len(value) <= 2048 and not re.search(r"[\x00-\x1f]", value), "invalid_property_value", key=key
    )
    if key in INTS:
        low, high = INTS[key]
        require(
            re.fullmatch(r"-?\d{1,20}", value) and low <= int(value) <= high,
            "invalid_property_value",
            key=key,
            minimum=low,
            maximum=high,
        )
    if key in BOOL:
        require(value in ("true", "false"), "invalid_property_value", key=key)
    if key in ENUMS:
        require(value in ENUMS[key], "invalid_property_value", key=key, choices=ENUMS[key])
    if key == "level-name":
        world_name(value)
    if key == "server-ip":
        require(re.fullmatch(r"[a-zA-Z0-9:_\-.%]*", value), "invalid_server_ip")


def edit(root, changes, apply=False):
    path = root / "server.properties"
    raw = read(path)
    lines, entries = parse(raw)
    nl = "\r\n" if b"\r\n" in raw else "\n"
    settings = {}
    for spec in changes:
        k, sep, v = spec.partition("=")
        require(sep and k not in settings, "invalid_or_duplicate_property", key=k)
        validate(k, v)
        settings[k] = v
    result = {
        "directory": str(root),
        "file": "server.properties",
        "exists": path.exists(),
        "current": {k: entries[k][0] for k in SUMMARY if k in entries},
        "changes": [],
        "applied": False,
    }
    require(changes or not apply, "missing_property_changes")
    for k, v in settings.items():
        old, start, end = entries.get(k, (None, None, None))
        if old == v:
            continue
        result["changes"].append({"key": k, "from": old, "to": v})
        line = k + "=" + encode(v) + nl
        if start is None:
            lines.append(line)
        else:
            lines[start] = line
            for j in range(start + 1, end):
                lines[j] = ""
    if not result["changes"] or not apply:
        return result
    if raw and not raw.endswith((b"\r", b"\n")) and any(k not in entries for k in settings):
        boundary = len(parse(raw)[0])
        if not "".join(lines[:boundary]).endswith(("\n", "\r")):
            lines.insert(boundary, nl)
    new = (codecs.BOM_UTF8 if raw.startswith(codecs.BOM_UTF8) else b"") + "".join(lines).encode(
        "utf-8", "surrogateescape"
    )
    verify = parse(new)[1]
    require(all(verify[k][0] == v for k, v in settings.items()), "property_roundtrip_failed")
    fd, tmp = tempfile.mkstemp(dir=root, prefix=".server-properties-")
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(new)
            out.flush()
            os.fsync(out.fileno())
        require(read(path) == raw, "configuration_changed")
        if path.exists():
            os.chmod(tmp, path.stat().st_mode & 0o777)
            os.replace(tmp, path)
        else:
            os.link(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)
    result.update(applied=True, restartRequired=True)
    return result
