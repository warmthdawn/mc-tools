"""Only persist reusable Java preferences. Destinations, sessions and game requests stay per-call."""

from copy import copy

from env import jvm
from common import atomic, cache_root, canonical, fingerprint, read_json, require


def prepare(opts, root, version):
    obj = copy(opts)
    marker = {
        "directory": str(root),
        "version": version,
        "kind": "server" if version is None else "client",
    }
    key = fingerprint(marker)
    path = cache_root() / "profiles" / (key + ".json")
    require(not path.is_symlink(), "invalid_launch_profile")
    before = read_json(path) if path.is_file() else {}
    require(not before or before.get("target") == marker, "invalid_launch_profile")
    stored = {} if obj.ignore_saved else before
    previous, _ = jvm.combine([], stored.get("jvm", []))
    combined, usage = jvm.combine(previous, obj.jvm, obj.min_memory, obj.memory)
    obj.jvm = combined
    obj.min_memory = None
    obj.memory = None
    obj.java = str(jvm.java_path(obj.java)) if obj.java else stored.get("java")
    if version is not None:
        obj.resolution = obj.resolution or stored.get("resolution")
    settings = {
        "target": marker,
        # configure() appends per-run Host paths and agents after we take this snapshot.
        "jvm": list(combined),
        "java": obj.java,
        "resolution": getattr(obj, "resolution", None),
    }
    persist = getattr(obj, "save", False)
    if persist:
        require(not getattr(obj, "run", False), "save_during_run", hint="Use client plan --save first.")
        require(
            not any(jvm.PRIVATE.search(arg) or "://" in arg for arg in combined),
            "private_option_not_saved",
        )
    return obj, (path, before, settings, persist, bool(stored), usage["replaced"])


def finish(profile):
    path, before, settings, persist, used, replaced = profile
    if persist:
        now = read_json(path) if path.is_file() else {}
        require(now == before, "launch_profile_changed")
        atomic(path, canonical(settings))
    return {"used": used, "saved": persist, "overrides": replaced}
