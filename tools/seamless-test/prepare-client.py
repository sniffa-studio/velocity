#!/usr/bin/env python3
"""Downloads a vanilla Minecraft client (jar, libraries, assets) from Mojang into a directory.

Usage: prepare-client.py <version> <target-dir> [seed-assets-dir]

The seed directory, if given, is an existing assets dir (with objects/) whose files are
hard-linked or copied instead of downloaded.
"""
import concurrent.futures
import hashlib
import json
import os
import shutil
import sys
import urllib.request

MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
RESOURCES = "https://resources.download.minecraft.net"


def fetch(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return response.read()


def download(url, path, sha1=None):
    if os.path.exists(path) and (sha1 is None or sha1_of(path) == sha1):
        return False
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = fetch(url)
    if sha1 is not None and hashlib.sha1(data).hexdigest() != sha1:
        raise RuntimeError("checksum mismatch for " + url)
    with open(path + ".part", "wb") as out:
        out.write(data)
    os.replace(path + ".part", path)
    return True


def sha1_of(path):
    digest = hashlib.sha1()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def allowed(rules):
    if not rules:
        return True
    result = False
    for rule in rules:
        os_rule = rule.get("os")
        if "features" in rule:
            continue
        if os_rule is None or os_rule.get("name") == "linux":
            result = rule["action"] == "allow"
    return result


def main():
    version, target = sys.argv[1], os.path.abspath(sys.argv[2])
    seed = sys.argv[3] if len(sys.argv) > 3 else None
    os.makedirs(target, exist_ok=True)

    manifest = json.loads(fetch(MANIFEST))
    entry = next(v for v in manifest["versions"] if v["id"] == version)
    info_path = os.path.join(target, "version.json")
    download(entry["url"], info_path, entry["sha1"])
    with open(info_path) as f:
        info = json.load(f)

    client = info["downloads"]["client"]
    download(client["url"], os.path.join(target, "client.jar"), client["sha1"])

    classpath = []
    jobs = []
    for library in info["libraries"]:
        if not allowed(library.get("rules")):
            continue
        artifact = library.get("downloads", {}).get("artifact")
        if not artifact:
            continue
        path = os.path.join(target, "libraries", artifact["path"])
        classpath.append(os.path.relpath(path, target))
        jobs.append((artifact["url"], path, artifact["sha1"]))
    classpath.append("client.jar")

    index = info["assetIndex"]
    index_path = os.path.join(target, "assets", "indexes", index["id"] + ".json")
    download(index["url"], index_path, index["sha1"])
    with open(index_path) as f:
        objects = json.load(f)["objects"]
    for obj in objects.values():
        digest = obj["hash"]
        path = os.path.join(target, "assets", "objects", digest[:2], digest)
        if os.path.exists(path):
            continue
        if seed:
            source = os.path.join(seed, "objects", digest[:2], digest)
            if os.path.exists(source):
                os.makedirs(os.path.dirname(path), exist_ok=True)
                try:
                    os.link(source, path)
                except OSError:
                    shutil.copyfile(source, path)
                continue
        jobs.append((RESOURCES + "/" + digest[:2] + "/" + digest, path, digest))

    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        downloaded = sum(pool.map(lambda job: download(*job), jobs))

    with open(os.path.join(target, "launch.env"), "w") as out:
        out.write("MC_VERSION=%s\n" % version)
        out.write("MC_MAIN=%s\n" % info["mainClass"])
        out.write("MC_ASSET_INDEX=%s\n" % index["id"])
        out.write("MC_CLASSPATH=%s\n" % ":".join(classpath))
    print("client %s ready in %s (%d files downloaded)" % (version, target, downloaded))


if __name__ == "__main__":
    main()
