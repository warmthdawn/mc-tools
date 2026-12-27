"""Single-instance journal for Host files created by mcenv, outside the pack."""
import os
from pathlib import Path
import re
import shutil
import tempfile

from common import Problem, atomic, cache_root, canonical, file_hash, fingerprint, read_json, require
from env import supervisor


def digest(path):
    require(not path.is_symlink() and (not path.exists() or path.is_file()),
            "host_file_conflict", file=str(path))
    return file_hash(path,"sha256") if path.exists() else None


class Installation:
    def __init__(self, root, target):
        self.root = root
        self.mods = root/"mods"
        self.home = cache_root()/"hosts"/fingerprint(str(root))
        self.file = self.home/"managed.json"
        self.target = {k:target[k] for k in ("mc","loader","side")}
        require(not self.home.is_symlink() and not self.file.is_symlink(), "invalid_host_history")
        self.state = read_json(self.file) if self.file.is_file() else {"target":self.target, "current":{}}
        for key in ("current","previous","pending"):
            for name,sha in self.state.get(key,{}).items():
                require(re.fullmatch(r"mcbench(?:-[a-z0-9_]+)?\.jar",name) and
                        re.fullmatch("[a-f0-9]{64}",sha), "invalid_host_history")
        self.current = self.state["current"]

    def status(self):
        return {"managed":sorted(self.current), "canRollback":"previous" in self.state,
                "interrupted":"pending" in self.state}

    def check(self, recover=False):
        state = supervisor.snapshot(supervisor.directory(self.root))
        require(state["status"] in supervisor.FINAL and state["status"]!="orphaned",
                "host_process_active", runId=state.get("runId"), status=state["status"])
        require(self.state["target"] == self.target, "host_target_changed", expected=self.state["target"])
        require(recover or "pending" not in self.state,"host_update_interrupted",hint="mcenv host --rollback")
        self._verify(self.current,self.state.get("pending",{}),recover)

    def _verify(self, before, after, recovering):
        # Complete the whole preflight before modifying even one archive.
        for name in sorted(before.keys()|after.keys()):
            path = self.mods/name
            actual = digest(path)
            require(actual == before.get(name) or recovering and actual == after.get(name),
                    "host_file_conflict", file=str(path), actual=actual, expected=before.get(name))

    def save(self, source, sha):
        dest = self.home/sha
        if not dest.exists():
            atomic(dest, source.read_bytes())
        require(digest(dest)==sha, "host_backup_damaged", file=str(dest))

    def _apply(self, before, after):
        changes = {"added":[], "updated":[], "removed":[]}
        self.mods.mkdir(exist_ok=True)
        require(not self.mods.is_symlink(), "invalid_instance")
        with tempfile.TemporaryDirectory(dir=self.root) as directory:
            for name,sha in after.items():
                stored = self.home/sha
                require(digest(stored)==sha,"host_backup_damaged",file=str(stored))
                part = Path(directory)/name
                shutil.copyfile(stored,part)
                require(digest(part)==sha,"host_backup_damaged",file=str(stored))
            self._verify(before,after,True)
            for name in sorted(before.keys()|after.keys()):
                dest = self.mods/name
                actual = digest(dest)
                if actual==after.get(name):
                    continue
                require(actual==before.get(name), "host_file_conflict", file=str(dest))
                if name not in after:
                    dest.unlink()
                    changes["removed"].append(str(dest))
                elif actual is None:
                    # No clobber even if another program creates this file mid-operation.
                    os.link(Path(directory)/name, dest)
                    changes["added"].append(str(dest))
                else:
                    os.replace(Path(directory)/name, dest)
                    changes["updated"].append(str(dest))
        self._verify(after,{},False)
        return changes

    def recover(self):
        # A process exit can leave any subset at either recorded digest.
        changes = self._apply(self.state["pending"],self.current)
        atomic(self.file,canonical({k:v for k,v in self.state.items() if k!="pending"}))
        return {**changes, "recovered":True}

    def commit(self, wanted):
        if wanted==self.current:
            return {"added":[], "updated":[], "removed":[]}
        self._verify(self.current,wanted,False)
        for name,sha in self.current.items():
            self.save(self.mods/name,sha)
        for sha in wanted.values():
            require(digest(self.home/sha)==sha,"host_backup_damaged",file=str(self.home/sha))
        atomic(self.file,canonical({**self.state,"pending":wanted}))
        try:
            changes = self._apply(self.current,wanted)
            atomic(self.file,canonical({"target":self.target,"current":wanted,"previous":self.current}))
            return changes
        except BaseException:
            # Leave the journal intact if a concurrent edit prevents restoration.
            self._apply(wanted,self.current)
            atomic(self.file,canonical(self.state))
            raise
