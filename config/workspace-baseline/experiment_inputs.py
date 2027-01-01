"""EXPERIMENT: the Kast build 0.0.6554 and its Mac baseline, which the three lost runners used."""
import hashlib, json, subprocess, sys, urllib.request
from pathlib import Path
root = Path(sys.argv[1]); product, layout = root / "product", root / "layout"
base = "https://github.com/amichne/kast/releases/download/developer-v0.0.6554"
def get(url, path, digest, *headers):
    path.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["curl", "-fsSL", "--retry", "5", "--retry-all-errors", *sum((["-H", h] for h in headers), []), "-o", str(path), url], check=True)
    with path.open("rb") as f: assert hashlib.file_digest(f, "sha256").hexdigest() == digest, url
get(f"{base}/build-record.json", product / "build-record.json", "4429f2ba158b765a3bdcc99b8d2d9f0e99aa1aab80f19a1d069a9fa912e72a34")
target = next(t for t in json.loads((product / "build-record.json").read_text())["targets"] if t["target"] == "macos-aarch64")
for part in (target["bundle"], target["runtime"], target["runtimeBase"], target["qualification"]["receipt"]):
    get(f"{base}/{part['name']}", product / "payload" / part["name"], part["sha256"])
package, digest = "amichne/kast-baseline-benchmark", "a3b8a9b254bc68eadcf4c0976515a9d04200205d0aa382dc04a5d6a61ad47792"
token = "Authorization: Bearer " + json.load(urllib.request.urlopen(f"https://ghcr.io/token?scope=repository:{package}:pull"))["token"]
def blob(kind, d, *h):
    d = d.removeprefix("sha256:"); path = layout / "blobs/sha256" / d
    get(f"https://ghcr.io/v2/{package}/{kind}/sha256:{d}", path, d, token, *h); return path
I, M = "application/vnd.oci.image.index.v1+json", "application/vnd.oci.image.manifest.v1+json"
index = blob("manifests", digest, "Accept: " + I)
for entry in json.loads(index.read_text())["manifests"]:
    if entry["annotations"]["io.github.amichne.kast.baseline.platform"] == "macos-aarch64":
        manifest = json.loads(blob("manifests", entry["digest"], "Accept: " + M).read_text())
        for part in (manifest["config"], *manifest["layers"]): blob("blobs", part["digest"])
(layout / "oci-layout").write_text('{"imageLayoutVersion":"1.0.0"}')
(layout / "index.json").write_text(json.dumps({"schemaVersion": 2, "mediaType": I, "manifests": [{"mediaType": I, "digest": "sha256:" + digest, "size": index.stat().st_size}]}))
