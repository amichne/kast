"""Reassemble a local install directory exclusively from verified GitHub release assets."""
import hashlib,json,os,re,shutil,sys
from pathlib import Path
if not __debug__:
    raise RuntimeError("Assertions required")
here=Path(__file__).resolve().parent
assets=Path((here/'assets-root').read_text().strip())
assert assets.is_relative_to('/dev/shm') and assets.resolve(strict=True)==assets
version=sys.argv[1]
assert re.fullmatch(r'0\.0\.[0-9]+',version)
release=here/'releases'/version
cert,=[row for row in json.loads((release/'checked.json').read_text()) if row['target']=='linux-x86_64' and row['version']==version]
files=json.loads((release/'metadata.json').read_text())['assets']
dest=assets/version
dest.mkdir(mode=0o700,exist_ok=True)
assert dest.resolve()==dest
payload=dest/'payload'
payload.mkdir(mode=0o700,exist_ok=True)
def checksum(file):
    with file.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
def check(file,record):
    assert not file.is_symlink() and file.is_file() and file.name==record['name']
    assert file.stat().st_size==record['size']
    assert 'sha256:'+checksum(file)==record['digest']
manifest,=[row for row in files if row["name"]=="build-record.json"]
source=release/manifest['name']
check(source,manifest)
if not (dest/source.name).exists():shutil.copyfile(source,dest/source.name)
check(dest/source.name,manifest)
names=[]
for kind in ('runtime','base','setup'):
    row,=[row for row in files if row['digest']=='sha256:'+cert[kind]]
    name=row['name']
    assert Path(name).name==name and 'linux-x86_64' in name
    check(assets/name,row)
    if not (payload/name).exists():os.link(assets/name,payload/name)
    check(payload/name,row)
    names.append(name)
assert sorted(names)==sorted(p.name for p in payload.iterdir())
print(dest)
