#!/usr/bin/env python3
"""Join an ACS VM to Alletra VV-sets, member VVs, backup snapsets, and clone VVs.

Name contract (≤31 chars):
  vvset   avs + first 12 hex of VM uuid
  snapset as  + first 10 hex of VM uuid + first 10 hex of backup uuid
  clone   ac  + first 12 hex of *new* ACS volume uuid  (not in the production vvset)

Usage (after load-env.sh):
  python3 scripts/trace_vm.py
  python3 scripts/trace_vm.py VM-UUID
  python3 scripts/trace_vm.py --vv vol-26-16-33-1026
  python3 scripts/trace_vm.py --vvset avsb9f3e805c5a7
"""
from __future__ import annotations

import argparse
import json
import os
import re
import ssl
import sys
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import acs_api  # noqa: E402

WWN_RE = re.compile(r"(?i)(?:^|[;\s])address=([^;]+)")
PROVIDER_RE = re.compile(r"(?i)providerName=([^;]+)")


def compact(uuid: str, n: int) -> str:
    hexid = (uuid or "").replace("-", "").lower()
    return (hexid + "0" * n)[:n]


def vvset_name(vm_uuid: str) -> str:
    return "avs" + compact(vm_uuid, 12)


def snapset_name(vm_uuid: str, backup_uuid: str) -> str:
    return "as" + compact(vm_uuid, 10) + compact(backup_uuid, 10)


def clone_name(volume_uuid: str) -> str:
    return "ac" + compact(volume_uuid, 12)


def first(d: dict, *keys, default=None):
    for k in keys:
        if k in d and d[k] not in (None, ""):
            return d[k]
    return default


def unwrap(resp: dict, *names):
    if not resp:
        return {}
    for n in names:
        if n in resp and isinstance(resp[n], dict):
            return resp[n]
    return resp


def as_list(resp: dict, item: str) -> list:
    for v in (resp or {}).values():
        if not isinstance(v, dict):
            continue
        if item in v:
            val = v[item]
            if val is None:
                return []
            return val if isinstance(val, list) else [val]
    return []


def acs_list(command: str, extra: dict) -> dict:
    try:
        return acs_api.request(command, extra)
    except SystemExit as e:
        print(f"ACS {command} failed: {e}", file=sys.stderr)
        return {}


def find_vm(vm_uuid: str, projectid: str | None) -> dict | None:
    attempts = [{"id": vm_uuid, "listall": "true"}]
    if projectid:
        attempts.append({"id": vm_uuid, "listall": "true", "projectid": projectid})
    for extra in attempts:
        vms = as_list(acs_list("listVirtualMachines", extra), "virtualmachine")
        for vm in vms:
            if vm.get("id") == vm_uuid:
                return vm
    return None


def find_volumes(vm_uuid: str, projectid: str | None) -> list:
    extra = {"virtualmachineid": vm_uuid, "listall": "true"}
    if projectid:
        extra["projectid"] = projectid
    return as_list(acs_list("listVolumes", extra), "volume")


def find_backups(vm_uuid: str, projectid: str | None) -> list:
    extra = {"virtualmachineid": vm_uuid, "listall": "true"}
    if projectid:
        extra["projectid"] = projectid
    return as_list(acs_list("listBackups", extra), "backup")


def parse_path(path: str) -> tuple[str | None, str | None]:
    if not path:
        return None, None
    wwn = None
    m = WWN_RE.search(path)
    if m:
        wwn = m.group(1).strip()
    name = None
    m = PROVIDER_RE.search(path)
    if m:
        name = m.group(1).strip()
    return name, wwn


def parse_external_id(raw) -> dict:
    if not raw:
        return {}
    if isinstance(raw, dict):
        return raw
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        return {"raw": str(raw)}


class Wsapi:
    def __init__(self):
        self.base = os.environ["ALLETRA_WSAPI_URL"].rstrip("/")
        self.user = os.environ["ALLETRA_USERNAME"]
        self.password = os.environ["ALLETRA_PASSWORD"]
        self.skip = os.environ.get("ALLETRA_SKIP_TLS", "true").lower() == "true"
        self.ctx = ssl.create_default_context()
        if self.skip:
            self.ctx.check_hostname = False
            self.ctx.verify_mode = ssl.CERT_NONE
        self.key = None

    def __enter__(self):
        self.key = self._json("POST", "/credentials", {"user": self.user, "password": self.password})["key"]
        return self

    def __exit__(self, *exc):
        if self.key:
            try:
                self._json("DELETE", "/credentials/" + self.key)
            except Exception:
                pass
        return False

    def get(self, path: str):
        try:
            return self._json("GET", path)
        except urllib.error.HTTPError as e:
            if e.code in (400, 404):
                return None
            raise

    def _json(self, method: str, path: str, body=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        req.add_header("Accept", "application/json")
        if self.key:
            req.add_header("X-HP3PAR-WSAPI-SessionKey", self.key)
        with urllib.request.urlopen(req, context=self.ctx, timeout=60) as resp:
            raw = resp.read().decode()
            return json.loads(raw) if raw else {}


def vol_brief(node: dict | None) -> str:
    if not node:
        return "MISSING"
    return (
        f"{node.get('name')}  copyOf={node.get('copyOf') or '-'}  "
        f"wwn={node.get('wwn')}  sizeMiB={node.get('sizeMiB')}  "
        f"prov={node.get('provisioningType')}  state={node.get('state')}"
    )


def members_of(ws: Wsapi, name: str) -> tuple[dict | None, list]:
    node = ws.get("/volumesets/" + name)
    if not node:
        return None, []
    return node, node.get("setmembers") or []


def all_sets(ws: Wsapi) -> list:
    body = ws.get("/volumesets") or {}
    return body.get("members") or []


def print_section(title: str):
    print()
    print("== " + title + " ==")


def trace_vm(vm_uuid: str, projectid: str | None) -> int:
    vm = find_vm(vm_uuid, projectid)
    if not vm:
        print(f"ACS VM not found: {vm_uuid}", file=sys.stderr)
        return 1
    projectid = vm.get("projectid") or projectid
    vols = find_volumes(vm_uuid, projectid)
    backups = find_backups(vm_uuid, projectid)
    expected_vvset = vvset_name(vm_uuid)
    vm_frag10 = compact(vm_uuid, 10)

    print_section("ACS VM")
    print(
        f"{vm.get('name')}  {vm.get('id')}  state={vm.get('state')}  "
        f"project={vm.get('project') or '-'}  offering={vm.get('backupofferingid') or '-'}"
    )
    print(f"expected vvset  {expected_vvset}")
    if not vm.get("backupofferingid"):
        print("  not on alletramp — no vvset/snaps until assigned. "
              "create-from-backup dest VVs are new ACS names (vol-…), not ac*; "
              "offline copy leaves copyOf empty (independent base VVs).")

    print_section("ACS disks")
    acs_vvs = []
    for v in sorted(vols, key=lambda x: (x.get("deviceid") is None, x.get("deviceid") or 0)):
        vv, wwn = parse_path(v.get("path") or "")
        acs_vvs.append(vv)
        clone = clone_name(v.get("id"))
        marker = " clone-name=" + clone if (vv or "").startswith("ac") else ""
        print(
            f"  {v.get('type'):8} dev={v.get('deviceid')}  {v.get('id')}  "
            f"{v.get('state')}  store={v.get('storage')}  vv={vv or '-'}  wwn={wwn or '-'}{marker}"
        )

    with Wsapi() as ws:
        print_section("Array VVs for ACS disks")
        for n in acs_vvs:
            if not n:
                print("  (disk has no VV name in path)")
                continue
            print("  " + vol_brief(ws.get("/volumes/" + n)))

        print_section("Array vvset " + expected_vvset)
        setnode, members = members_of(ws, expected_vvset)
        if not setnode:
            print("  NOT ON ARRAY (VM may not be on the alletramp offering, or assign never created the set)")
        else:
            print(f"  members={members}")
            for m in members:
                print("    " + vol_brief(ws.get("/volumes/" + m)))
            acs_set = {n for n in acs_vvs if n}
            arr_set = set(members)
            extra = sorted(arr_set - acs_set)
            missing = sorted(acs_set - arr_set)
            # clones are not supposed to be in the production vvset
            missing_prod = [n for n in missing if not n.startswith("ac")]
            extra_ok = extra
            if missing_prod:
                print(f"  ACS disks not in vvset: {missing_prod}")
            if extra_ok:
                print(f"  vvset members not on this ACS VM: {extra_ok}")
            clones_in_set = [n for n in extra_ok if n.startswith("ac")]
            if not missing_prod and not extra_ok:
                print("  ACS disk VV names match vvset members")
            elif clones_in_set and not missing_prod:
                print("  clone VV(s) in vvset (next takeBackup reconcile adds Ready disks, including attached restores)")

        print_section("ACS backups → array snapsets")
        if not backups:
            print("  none")
        acs_snapsets = []
        for b in sorted(backups, key=lambda x: x.get("created") or ""):
            ext = parse_external_id(b.get("externalid"))
            snapset = ext.get("snapset") or snapset_name(vm_uuid, b.get("id"))
            acs_snapsets.append(snapset)
            snaps = ext.get("snaps") or []
            print(
                f"  {b.get('id')}  {b.get('status')}  {b.get('created')}  "
                f"snapset={snapset}  snaps={snaps}"
            )
            snode, smembers = members_of(ws, snapset)
            if not snode:
                print("    ARRAY snapset MISSING")
                continue
            print(f"    array members={smembers}")
            for snap in smembers:
                print("      " + vol_brief(ws.get("/volumes/" + snap)))
            if snaps and sorted(snaps) != sorted(smembers):
                print(f"    mismatch ACS snaps {snaps} vs array {smembers}")

        print_section("Array snapsets for this VM (as" + vm_frag10 + "*)")
        orphans = []
        found = []
        for s in all_sets(ws):
            name = s.get("name") or ""
            if name.startswith("as" + vm_frag10):
                found.append(name)
                if name not in acs_snapsets:
                    orphans.append(name)
                print(f"  {name}  members={s.get('setmembers')}")
        if not found:
            print("  none")
        if orphans:
            print(f"  on array but no ACS backup row: {orphans}")

        print_section("Clone VVs on this VM (ac*)")
        clones = [n for n in acs_vvs if n and n.startswith("ac")]
        if not clones:
            print("  none attached")
        for n in clones:
            print("  " + vol_brief(ws.get("/volumes/" + n)))
    return 0


def vm_uuid_from_vvset(name: str) -> str | None:
    if not name or not name.startswith("avs") or len(name) < 15:
        return None
    frag = name[3:]
    extra = {"listall": "true"}
    if os.environ.get("ACS_PROJECT_ID"):
        extra["projectid"] = os.environ["ACS_PROJECT_ID"]
    vms = as_list(acs_list("listVirtualMachines", extra), "virtualmachine")
    for vm in vms:
        if compact(vm.get("id") or "", 12) == frag:
            return vm.get("id")
    return None


def trace_from_array(vv: str | None, vvset: str | None) -> int:
    with Wsapi() as ws:
        target_set = vvset
        if vv:
            node = ws.get("/volumes/" + vv)
            print_section("Array volume " + vv)
            print("  " + vol_brief(node))
            if not node:
                return 1
            owners = []
            for s in all_sets(ws):
                if vv in (s.get("setmembers") or []):
                    owners.append(s.get("name"))
            print(f"  in sets: {owners or '-'}")
            for n in owners or []:
                if n.startswith("avs"):
                    target_set = n
                    break
            if not target_set:
                copy_of = (node or {}).get("copyOf")
                if copy_of and copy_of != vv:
                    print(f"  copyOf {copy_of} — tracing parent")
                    return trace_from_array(copy_of, None)
        if target_set:
            print_section("Array vvset " + target_set)
            _, members = members_of(ws, target_set)
            print(f"  members={members}")
            vm_uuid = vm_uuid_from_vvset(target_set)
            if vm_uuid:
                print(f"  ACS VM uuid {vm_uuid}")
                return trace_vm(vm_uuid, os.environ.get("ACS_PROJECT_ID"))
            print("  no ACS VM with matching uuid fragment (removed VM, or different project)")
            return 0
    print("nothing to trace", file=sys.stderr)
    return 2


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description="Trace ACS VM ↔ Alletra vvset / VVs / snapsets")
    parser.add_argument("vm", nargs="?", help="ACS VM uuid (default ACS_VM_ID)")
    parser.add_argument("--vv", help="start from an array VV name")
    parser.add_argument("--vvset", help="start from an array VV-set name")
    args = parser.parse_args(argv[1:])
    projectid = os.environ.get("ACS_PROJECT_ID") or os.environ.get("ACS_PROJECTID")
    if args.vv or args.vvset:
        return trace_from_array(args.vv, args.vvset)
    vm_uuid = args.vm or os.environ.get("ACS_VM_ID")
    if not vm_uuid:
        print("pass a VM uuid or set ACS_VM_ID", file=sys.stderr)
        return 2
    return trace_vm(vm_uuid, projectid)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
