"""Shared Java selection, argument merging, and redaction for local Minecraft processes."""

from __future__ import annotations

import os
import re
import shutil
import subprocess
from pathlib import Path

from common import Problem, require

PRIVATE = re.compile(
    r"token|password|passwd|secret|api[-_.]?key|session(?:[-_.]?id)?|client[-_.]?id|xuid|uuid|username|auth(?:lib)?[._-]",
    re.I,
)
JAVA_ENV = ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH")
RESERVED = {
    "-jar",
    "-p",
    "-m",
    "-cp",
    "-classpath",
    "--class-path",
    "--module",
    "--module-path",
    "--",
    "--source",
    "--dry-run",
    "-version",
    "--version",
    "-help",
    "--help",
    "--help-extra",
    "-h",
    "-?",
    "-X",
    "--list-modules",
    "--describe-module",
    "-d",
    "--validate-modules",
    "--disable-@files",
}
TAKES_VALUE = {
    "--add-opens",
    "--add-exports",
    "--add-reads",
    "--add-modules",
    "--limit-modules",
    "--enable-native-access",
    "--patch-module",
    "--upgrade-module-path",
}


def clean_env():
    return {
        k: v
        for k, v in os.environ.items()
        if k not in JAVA_ENV
        and not PRIVATE.search(k)
        and k not in ("CURSEFORGE_API_KEY", "CCL_CURSEFORGE_API_KEY")
    }


_SECRET_VALUE = re.compile(
    r"(?i)((?:--|-D)?(?:[\w-]{1,64}[.-])?(?:access[-_]?token|refresh[-_]?token|password|passwd|secret|"
    r"api[-_.]?key|session[-_.]?id|client[-_.]?id|xuid|uuid|username|token)\b[\"']?(?:[ \t]*[:=,][ \t]*|[ \t]+))"
    r"(?:\"(?:\\.|[^\\\"\r\n])*\"|'(?:\\.|[^\\'\r\n])*'|[^\s,;\]}]+)"
)


def redact(value):
    """Filter account flags, bearer values, signed URLs and JVM properties before output."""
    if PRIVATE.search(value):
        value = _SECRET_VALUE.sub(r"\1<redacted>", value)
    value = re.sub(r"(?i)(https?://)[^/\s@]+:[^/\s@]+@", r"\1<redacted>@", value)
    value = re.sub(r"(?i)(Bearer[ \t]+)\S+", r"\1<redacted>", value)
    value = re.sub(r"(https?://[^\s?]+)\?\S+", r"\1?<redacted>", value)
    return re.sub(r"\beyJ[\w-]+\.[\w-]+\.[\w-]+\b", "<redacted>", value)


def visible_args(args):
    result = []
    private_next = False
    for value in args:
        if private_next:
            result.append("<private>")
            private_next = False
        elif PRIVATE.search(value):
            private_next = bool(
                re.fullmatch(r"--?[a-zA-Z0-9_.-]+", value) and not value.startswith("-D")
            )
            result.append(value if private_next else "<private>")
        else:
            result.append(
                redact(value)
                if "://" in value or "eyJ" in value or "bearer" in value.lower()
                else value
            )
    return result


def java_path(path):
    exe = "java.exe" if os.name == "nt" else "java"
    resolved = Path(os.path.expanduser(path))
    if resolved.is_dir():
        resolved = resolved / "bin" / exe
    elif not resolved.is_file():
        resolved = Path(shutil.which(path) or path)
    require(resolved.is_file() and os.access(resolved, os.X_OK), "java_not_found", executable=str(path))
    return resolved.resolve()


def major(path):
    release = path.parent.parent / "release"
    if release.is_file():
        m = re.search(r'(?m)^JAVA_VERSION="?(?:1\.)?(\d+)', release.read_text(errors="replace"))
        if m:
            return int(m[1])
    return None


def select(requested, explicit=None):
    if explicit:
        exe = java_path(explicit)
        version = major(exe)
    else:
        options = [os.environ.get("JAVA_HOME"), shutil.which("java")]
        for parent, pattern in (
            ("~/.sdkman/candidates/java", "*"),
            ("/usr/lib/jvm", "*"),
            ("/Library/Java/JavaVirtualMachines", "*/Contents/Home"),
            ("~/Library/Java/JavaVirtualMachines", "*/Contents/Home"),
        ):
            options.extend(sorted(Path(parent).expanduser().glob(pattern)))
        found = {}
        for name in options:
            if name:
                try:
                    path = java_path(str(name))
                except Problem:
                    continue
                if path not in found:
                    found[path] = major(path)
        require(found, "java_not_found", hint="--java PATH")
        exe = min(
            found,
            key=lambda x: 0
            if requested and found[x] == requested
            else 1
            if found[x] and (not requested or found[x] >= requested)
            else 2
            if not found[x]
            else 3,
        )
        version = found[exe]
    return {
        "executable": str(exe),
        "major": version,
        "requested": requested,
        "mismatch": bool(requested and version and version != requested),
        "ignoredEnvironment": [name for name in JAVA_ENV if name in os.environ],
    }


def memory(s):
    require(isinstance(s, str) and re.fullmatch(r"[1-9]\d{0,12}[gGmMkK]?", s), "invalid_heap", value=s)
    return int(s[:-1]) * (1024 ** ("kmg".index(s[-1].lower()) + 1)) if s[-1].isalpha() else int(s)


def key(flag):
    if flag.startswith(("-Xmx", "-Xms", "-Xss")):
        return flag[:4]
    if flag.startswith("-D"):
        return flag.split("=", 1)[0]
    if flag.startswith("-XX:"):
        return flag.split("=", 1)[0].replace(":+", ":").replace(":-", ":")
    return None


def user_options(values):
    """Pack paired module flags as single options and keep launcher control separate."""
    result = []
    items = iter(values)
    for arg in items:
        if arg in TAKES_VALUE:
            value = next(items, None)
            require(value and not value.startswith(("-", "@")), "missing_jvm_value", option=arg)
            arg = arg + "=" + value
        require(
            arg.startswith("-")
            and arg.partition("=")[0] not in RESERVED
            and not re.search(r"[\x00\r\n]", arg),
            "invalid_jvm_argument",
            hint="One JVM option per --jvm, use --jvm=-Dname=value",
        )
        for alias, canonical in (("-XX:MaxHeapSize=", "-Xmx"), ("-XX:InitialHeapSize=", "-Xms")):
            if arg.startswith(alias):
                arg = canonical + arg[len(alias) :]
        result.append(arg)
    return result


def combine(defaults, custom, minimum=None, maximum=None):
    merged, indexes, replaced = [], {}, []
    extra = user_options(custom)
    for prop, raw in (("-Xms", minimum), ("-Xmx", maximum)):
        if raw is not None:
            memory(raw)
            extra.append(prop + raw)
    for arg in [*defaults, *extra]:
        opt = key(arg)
        if opt and opt in indexes:
            merged[indexes[opt]] = arg
            replaced.append(opt if not PRIVATE.search(opt) else "<private>")
        else:
            if opt:
                indexes[opt] = len(merged)
            merged.append(arg)
    heap = {k[2:]: merged[indexes[k]][4:] for k in ("-Xms", "-Xmx") if k in indexes}
    sizes = {k: memory(v) for k, v in heap.items()}
    require(sizes.get("ms", 0) <= sizes.get("mx", float("inf")), "heap_min_exceeds_max", heap=heap)
    gc = [
        v[8:]
        for v in merged
        if re.fullmatch(r"-XX:\+Use(?:G1|Z|Shenandoah|Parallel|Serial|Epsilon)GC", v)
    ]
    require(len(gc) <= 1, "conflicting_gc", collectors=gc)
    return merged, {
        "initial": heap.get("ms"),
        "maximum": heap.get("mx"),
        "replaced": sorted(set(replaced)),
    }


def without_agents(opts, args):
    # Even --dry-run executes premain. Only strip our own agent flags.
    args = list(args)
    excluded = []
    for key in ("plugin_agent", "virtual_agent"):
        agent = getattr(opts, key, None)
        if agent:
            args.remove(agent)
            excluded.append(Path(agent).stem)
    return args, excluded


def dry_run(java, args, cwd, *, prefix_length=None):
    require(not java["major"] or java["major"] >= 9, "java_dry_run_requires_9")
    # Avoid loading instrumentation and alternate JVM components during a preflight.
    forbidden = (
        "-javaagent",
        "-agentlib",
        "-agentpath",
        "-Xrun",
        "-Xbootclasspath",
        "-Djava.system.class.loader",
        "-Djava.security.manager",
        "--patch-module",
        "-XX:OnError",
        "-XX:OnOutOfMemoryError",
        "-XX:Flags",
        "-XX:VMOptionsFile",
        "-XX:+StartAttachListener",
        "-Xlog:",
        "-Xloggc:",
        "-XX:StartFlightRecording",
        "-XX:+FlightRecorder",
        "-XX:SharedArchiveFile",
        "-XX:ArchiveClassesAtExit",
    )
    require(
        not any(
            v.startswith(forbidden)
            or v.startswith("@")
            or v in ("-version", "--version", "-h", "-help", "--help", "-?", "-X", "--list-modules")
            for v in args[:prefix_length]
        ),
        "unsafe_dry_run_option",
        hint="Review instrumentation or external JVM input before launching.",
    )
    try:
        p = subprocess.run(
            [java["executable"], "--dry-run", *args],
            cwd=cwd,
            env=clean_env(),
            stdin=subprocess.DEVNULL,
            capture_output=True,
            timeout=40,
        )
    except subprocess.TimeoutExpired as exc:
        from env.diagnostics import capture
        raise Problem("jvm_check_timeout", diagnostic=capture(exc.stdout, exc.stderr)) from None
    if p.returncode:
        from env.diagnostics import capture
        raise Problem("jvm_check_failed", exitCode=p.returncode, diagnostic=capture(p.stdout, p.stderr))
    return {"exitCode": p.returncode, "mode": "java --dry-run", "mainInvoked": False}
