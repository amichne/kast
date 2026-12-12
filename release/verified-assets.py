"""Verify release identity and receipts against source and data from GitHub before comparing versions."""
from pathlib import Path
from hashlib import file_digest
import argparse,json,re,subprocess

p=argparse.ArgumentParser()
p.add_argument('version')
p.add_argument('--download',choices=['bundle','runtime','base'],action='append')
p.add_argument('--dest',type=Path)
args=p.parse_args()
if not __debug__:raise RuntimeError('Run without -O to verify every assertion')
version=args.version
assert re.fullmatch(r'0\.0\.[0-9]+',version)
tag='developer-v'+version
d=Path(__file__).resolve().parent/'releases'/version
def load(f):return json.loads((d/f).read_text())
def digest(f):
    with f.open('rb') as source:return file_digest(source,'sha256').hexdigest()
metadata=load('metadata.json')
assert metadata['tag_name']==tag
entries={e['name']:e for e in metadata['assets']}
assert len(entries)==len(metadata['assets'])
def verify(f,expected):
    asset=entries[f.name]
    assert asset['digest']=='sha256:'+expected
    assert f.stat().st_size==asset['size']
    assert digest(f)==expected
record=load('build-record.json')
revision=record['sourceRevision']
assert re.fullmatch(r'[0-9a-f]{40}',revision) and revision==metadata['target_commitish']
assert record['repository']=='amichne/kast' and record['version']==version
assert subprocess.check_output(['git','rev-parse',revision+'^{tree}'],text=True).strip()==record['sourceTree']
record_digest=digest(d/'build-record.json')
verify(d/'build-record.json',record_digest)
assert set(t['target'] for t in record['targets'])=={'linux-x86_64','macos-aarch64'}
files={}
results=[]
for t in record['targets']:
    target=t['target']
    def check_file(item):
        name=item['name']
        assert Path(name).name==name and re.fullmatch(r'[a-z0-9_\.\-]+',name)
        assert entries[name]['size']==item['bytes'] and entries[name]['digest']=='sha256:'+item['sha256']
        return name
    q=t['qualification']
    artifact=check_file(q['receipt'])
    assert artifact=='qualification-'+target+'.json'
    verify(d/artifact,q['receipt']['sha256'])
    receipt=load(artifact)
    name='acceptance-'+target+'.json'
    accepted=load(name)
    verify(d/name,entries[name]['digest'].removeprefix('sha256:'))
    assert accepted['target']==target and accepted['buildRecordSha256']==record_digest
    assert accepted['qualification']==receipt['qualification']==q['outcome']=='COMPLETE'
    assert accepted['qualificationStage']=='INSTALLED_PRODUCT_NATIVE' and receipt['qualificationStage']=='COMPONENT_ASSEMBLY'
    assert accepted['sourceRevision']==receipt['sourceRevision']==revision
    assert accepted['controlSha256']==receipt['controlSha256']==q['controlSha256']
    assert q['kind']=='NATIVE'
    assert q['composition']==receipt['composition']
    # See packaging/internal/installation/managed_release.py, validate the original runtime and the overlay separately.
    assert receipt['runtimeSha256']==q['composition']['nativeRuntimeSha256']
    assert receipt['bundleSha256']==q['bundleSha256']
    assert q['composition']['runtimeSha256']==q['runtimeSha256']
    for kind in ('bundle','runtime'):
        name=check_file(t[kind])
        assert t[kind]['sha256']==q[kind+'Sha256']
        if target=='linux-x86_64':files[kind]=name
    base=q['composition']['baseSha256']
    name='kast-runtime-base-'+target+'-'+base+'.zip'
    assert entries[name]['digest']=='sha256:'+base
    if target=='linux-x86_64':files['base']=name
    cases=accepted['completedCases']
    assert {'FRESH_INSTALL','STOP_RESTART','CLI_SEMANTICS','MCP_SEMANTICS','DIFFERENT_BUILD_UPGRADE_QUERY','UNINSTALL'}.issubset(cases)
    results.append(dict(version=version,commit=revision,tree=record['sourceTree'],target=target,
       control=q['controlSha256'],runtime=q['runtimeSha256'],base=base,setup=q['bundleSha256'],cases=cases))
    print(version,revision[:9],target,len(cases),'native cases checked against release metadata',flush=True)
(d/'checked.json').write_text(json.dumps(results,indent=2)+'\n')
for kind in args.download or ():
    name=files[kind]
    dest=args.dest
    assert dest and dest.is_absolute() and dest.is_dir() and dest.resolve()==dest
    file=dest/name
    assert not file.is_symlink()
    if not file.exists():
        subprocess.run(['gh','release','download','-R','amichne/kast',tag,'-D',str(dest),'-p',name],check=True)
    verify(file,entries[name]['digest'].removeprefix('sha256:'))
    print(file.name,file.stat().st_size,'verified',flush=True)

