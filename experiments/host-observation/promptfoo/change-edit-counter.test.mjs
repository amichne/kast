import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { register } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

// Pi supplies the TypeBox schema builder in a real participant.
const schema = 'export const Type = new Proxy({}, {get:()=>()=>({})});';
register('data:text/javascript,'+encodeURIComponent(`export async function resolve(name, context, next) {
  if(name==='typebox') return {url:'data:text/javascript,'+encodeURIComponent(${JSON.stringify(schema)}),shortCircuit:true};
  return next(name,context);
}`));

test('even rejected direct and recipe lookups carry the edit counter hidden from the participant', async t=>{
  const root=mkdtempSync(join(tmpdir(),'e13-verification-counter-'));
  t.after(()=>rmSync(root,{recursive:true,force:true}));
  const file='core/src/main/kotlin/Counter.kt';
  mkdirSync(dirname(join(root,file)),{recursive:true});
  writeFileSync(join(root,file),'fun before() = Unit\n');
  const git=(...args)=>execFileSync('git',['-C',root,...args],{encoding:'utf8'}).trim();
  git('init','-q');
  git('add','.');
  git('-c','user.name=test','-c','user.email=test@example.invalid','commit','-qm','fixture');
  process.env.KAST_CORPUS_WORKSPACE=root;
  process.env.KAST_CORPUS_REVISION=git('rev-parse','HEAD');
  process.env.KAST_CORPUS_GIT=execFileSync('which',['git'],{encoding:'utf8'}).trim();
  process.env.KAST_CORPUS_KAST='/usr/bin/false';
  process.env.KAST_CORPUS_RECIPE='/usr/bin/false';
  const tools=new Map();
  const {default:install}=await import('./change-tool.ts');
  install({registerTool:tool=>tools.set(tool.name,tool)});
  const rejected=async counter=>{
    for(const name of ['kast','kast_recipe']){
      const r=await tools.get(name).execute('test',{argv:['invalid-command']});
      assert.equal(r.isError,true);
      assert.equal(r.details.editsBefore,counter);
      assert.doesNotMatch(JSON.stringify(r.content),/editsBefore/);
    }
  };
  await rejected(0);
  const write=await tools.get('replace_text').execute('test',{path:file,before:'before',after:'after'});
  assert.equal(write.details.edit,1);
  await rejected(1);
  const stale=await tools.get('replace_text').execute('test',{path:file,before:'before',after:'after'});
  assert.equal(stale.isError,true);
  await rejected(1);
});
