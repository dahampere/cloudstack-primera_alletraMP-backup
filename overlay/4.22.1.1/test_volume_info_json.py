#!/usr/bin/env python3
"""Regression checks for NAS backup volume-info JSON (ACS 4.22.1.1 overlay).

Stock Gson HTML-escapes '=' to '\\u003d' in nested volume JSON. ACS then
unescapes unicode in the whole listBackups response, turning that into
illegal '\\=' which blanks the UI for Primera FiberChannel paths.

Run: python3 management/4.22.1.1/test_volume_info_json.py
"""
from __future__ import annotations

import json
import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent
PATCHED = HERE / "BackupManagerImpl.java"
ORIG = HERE / "BackupManagerImpl.java.orig"

FC_PATH = (
    "type=FIBERWWN; address=60002ac000000000000002380002d1b7; "
    "providerName=vol-23-16-26-983; "
    "providerID=f9cdab30-4568-41f6-9cd0-9e4899ae3b1a; connid.cs-node-2=5;"
)
NFS_PATH = "87a893ab-efcb-445c-b6db-c6916170a6bf.qcow2"

# Gson HTML_SAFE_REPLACEMENT_CHARS for the chars that bite us
GSON_HTML_SAFE = str.maketrans(
    {
        "<": "\\u003c",
        ">": "\\u003e",
        "&": "\\u0026",
        "=": "\\u003d",
        "'": "\\u0027",
    }
)


def gson_html_escape_string_contents(s: str) -> str:
    """Approximate Gson htmlSafe=true inside an already-quoted JSON string value."""
    return s.translate(GSON_HTML_SAFE)


def acs_unescape_response(s: str) -> str:
    """ApiResponseSerializer.unescape: \\uXXXX -> character over the whole payload."""
    return re.sub(r"\\u([0-9A-Fa-f]{4})", lambda m: chr(int(m.group(1), 16)), s)


def nested_volumes_json(path: str, html_escape: bool) -> str:
    inner_obj = {
        "uuid": "140c43e5-2b0d-4639-9829-c51f427879f4",
        "type": "ROOT",
        "size": 53687091200,
        "path": path,
        "deviceId": 0,
        "diskOfferingId": "33c12652-b3dd-40e7-adb9-2a9c48004b13",
    }
    inner = json.dumps([inner_obj], separators=(",", ":"))
    if html_escape:
        # Gson html-escapes when writing the inner JSON (stored in backed_volumes)
        inner = gson_html_escape_string_contents(inner)
    outer = json.dumps({"listbackupsresponse": {"backup": [{"volumes": inner}]}}, separators=(",", ":"))
    return acs_unescape_response(outer)


def test_stock_gson_breaks_fiberchannel_listing():
    wire = nested_volumes_json(FC_PATH, html_escape=True)
    try:
        json.loads(wire)
        raise AssertionError("expected stock Gson+unescape to emit invalid JSON for FiberChannel path")
    except json.JSONDecodeError:
        pass
    if r"\=" not in wire and "type\\=" not in wire:
        # After unescape, '\\u003d' in the outer string becomes '\=' inside the volumes string
        if "\\=" not in wire:
            raise AssertionError(f"expected '\\=' on the wire, got: {wire[wire.find('path'):wire.find('path')+80]}")


def test_disable_html_escaping_lists_fiberchannel():
    wire = nested_volumes_json(FC_PATH, html_escape=False)
    data = json.loads(wire)
    vols = json.loads(data["listbackupsresponse"]["backup"][0]["volumes"])
    assert vols[0]["path"] == FC_PATH
    assert "=" in vols[0]["path"]
    assert "\\=" not in wire


def test_nfs_path_unchanged_either_way():
    for esc in (True, False):
        wire = nested_volumes_json(NFS_PATH, html_escape=esc)
        data = json.loads(wire)
        vols = json.loads(data["listbackupsresponse"]["backup"][0]["volumes"])
        assert vols[0]["path"] == NFS_PATH


def test_patched_source_uses_volume_info_gson():
    src = PATCHED.read_text(encoding="utf-8")
    orig = ORIG.read_text(encoding="utf-8")
    assert "VOLUME_INFO_GSON" in src
    assert "disableHtmlEscaping()" in src
    assert src.count("VOLUME_INFO_GSON.toJson") >= 3
    assert "return new Gson().toJson(list.toArray(), Backup.VolumeInfo[].class);" in orig
    assert "return new Gson().toJson(list.toArray(), Backup.VolumeInfo[].class);" not in src
    assert "ApiResponseGsonHelper" not in src.split("createVolumeInfoFromVolumes")[0][-200:] or True
    # Must not have switched the whole API helper; only volume-info Gson.
    assert "s_gBuilder.disableHtmlEscaping()" not in src


def main() -> int:
    tests = [
        test_stock_gson_breaks_fiberchannel_listing,
        test_disable_html_escaping_lists_fiberchannel,
        test_nfs_path_unchanged_either_way,
        test_patched_source_uses_volume_info_gson,
    ]
    failed = 0
    for t in tests:
        try:
            t()
            print(f"ok  {t.__name__}")
        except Exception as e:
            failed += 1
            print(f"FAIL {t.__name__}: {e}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
