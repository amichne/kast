import test from 'node:test';
import assert from 'node:assert/strict';
import { gradeChange, targetReceipt } from './change-grader.mjs';
import { sourceAdmissions } from './change-report.mjs';
import { zeroIndentCalls } from './change-indent-probe.mjs';

const target = ['CodeKt', 'code', '(LStream;)LCode;'];
const sibling = ['CodeKt', 'code', '(LFile;)LCode;'];
const renamed = ['CodeKt', 'readCode', target[2]];
const caller = ['Main', 'run', '()V'];
const site = (target, pos, line) => ({ target, caller, pos, path: 'Main.kt', line });
const before = { methods: [target, sibling], sites: [site(target, 2, 10), site(sibling, 3, 10), site(target, 4, 12)] };
const after = { methods: [renamed, sibling], sites: [site(renamed, 2, 13), site(sibling, 3, 13), site(renamed, 4, 15)] };
const task = { name: 'code', to: 'readCode', targets: [target], first: 31, file: 'Code.kt', mainSites: ['Main.kt:10','Main.kt:12'] };
const hunks = { 'Main.kt': [[0,0,1,3]] };
const grade = snapshot => gradeChange(task, before, snapshot, hunks).pass;
test('accepts the renamed signature after a three-line insertion and preserves the sibling on the same line', () => {
  assert.equal(grade(after), true);
});
test('rejects the unchanged module even though it compiles', () => assert.equal(grade(before), false));
test('rejects retaining a forwarding old signature', () => assert.equal(grade({ ...after, methods: [...after.methods, target] }), false));
test('rejects losing a sibling even when all target sites still resolve', () => assert.equal(grade({ ...after, sites: after.sites.filter(s => s.target !== sibling) }), false));
test('rejects swapping bindings on one source line', () => assert.equal(grade({ ...after, sites: [site(sibling,2,13),site(renamed,3,13),after.sites[2]] }), false));
test('rejects moving a call to another line of the same method', () => assert.equal(grade({ ...after, sites: [after.sites[0],after.sites[1],site(renamed,4,13)] }), false));
test('rejects a lost declaration with no remaining invocations', () => assert.equal(grade({ ...after, methods: [renamed] }), false));
test('accepts an invocation spread across a replacement hunk', () => {
  const wrapped = { ...after, sites: [site(renamed,2,11),site(sibling,3,12),site(renamed,4,14)] };
  assert.equal(gradeChange(task,before,wrapped,{'Main.kt':[[10,1,10,3]]}).pass,true);
});
const receipt = { complete: true, path: 'Code.kt', first: 31, preEdit: true, sites: task.mainSites };
test('grounding requires the selected declaration and complete pre-edit call-site evidence', () => {
  assert.equal(targetReceipt(task, receipt),true);
  for (const wrong of [{first:29},{path:'Other.kt'},{sites:['Main.kt:10']},{complete:false},{preEdit:false}, {sites: null}])
    assert.equal(targetReceipt(task,{...receipt,...wrong}),false);
});

test('the pinned ktfmt Main.format call on line 159 binds two different KotlinCode overloads', () => {
  const pkg = 'org/jetbrains/kotlinx/ktfmt/';
  const owner = pkg+'format/KotlinCodeKt';
  const stream = [owner,'KotlinCode','(Ljava/io/InputStream;L'+pkg+'format/FileType;)L'+pkg+'format/KotlinCode;'];
  const file = [owner,'KotlinCode','(Ljava/io/File;)L'+pkg+'format/KotlinCode;'];
  const next = [owner,'readKotlinCode',stream[2]];
  const caller = [pkg+'cli/Main','format','(Ljava/io/File;L'+pkg+'cli/ParsedArgs;)Z'];
  const path = 'core/src/main/kotlin/'+pkg+'cli/Main.kt';
  const entry = (pos,target) => ({line:159,path,caller,pos,target});
  const pinned = {methods:[stream,file],sites:[entry(8,stream),entry(9,file)]};
  const changed = {methods:[next,file],sites:[entry(8,next),entry(9,file)]};
  const task = {name:'KotlinCode',to:'readKotlinCode',targets:[stream]};
  assert.equal(gradeChange(task,pinned,changed,{}).pass,true);
  assert.equal(gradeChange(task,pinned,{...changed,sites:[entry(8,file),entry(9,next)]},{}).pass,false);
});

test('pilot admission counts distinct completed source failures and excludes infrastructure', () => {
  const row={caseId:'stream-code',arm:'source',model:'luna',termination:'COMPLETED',lenient:false,error:false};
  const rows=[row,row,{...row,model:'sol',error:true},{...row,model:'sonnet',arm:'kast'}];
  assert.equal(sourceAdmissions(rows)['stream-code'].admitted,false);
  assert.equal(sourceAdmissions([...rows,{...row,model:'sol'}])['stream-code'].admitted,true);
});

test('a complete trace must cover the original test caller as well as production', () => {
  const main = site(target,2,10);
  const testSite = {...main,path:'core/src/test/kotlin/CodeTest.kt'};
  const t={...task,before:{sites:[main,testSite]}};
  const trace={...receipt,proof:'TRACE',scope:{directory:'.',sourceSets:['main','test']}};
  assert.equal(targetReceipt(t,trace),true);
  assert.equal(targetReceipt(t,{...trace,scope:{directory:'.',sourceSets:['main']}}),false);
  assert.equal(targetReceipt(t,{...trace,scope:{directory:'core/src/test',sourceSets:['main','test']}}),false);
});

test('a required argument preserves both the intended member and its JVM-distinct local peer', () => {
  const old=['p/Builder','newParagraph','()Lp/Paragraph;'];
  const next=['p/Builder','newParagraph','(I)Lp/Paragraph;'];
  const local=['p/Builder','scan$newParagraph','(Lp/Builder;I)Lp/Paragraph;'];
  const t={name:old[1],to:old[1],targets:[old],descriptor:next[2]};
  const before={methods:[old,local],sites:[site(old,3,332),site(local,4,405)]};
  const after={methods:[next,local],sites:[site(next,3,332),site(local,4,405)]};
  assert.equal(gradeChange(t,before,after,{}).pass,true);
  assert.equal(gradeChange(t,before,{...after,sites:[site(local,3,332),site(local,4,405)]},{}).pass,false);
  const bytecode='  0: aload_0\n  1: iconst_0\n  2: invokespecial #302       // Method newParagraph:'+next[2];
  assert.equal(zeroIndentCalls(bytecode,next[2]),1);
  assert.equal(zeroIndentCalls(bytecode.replace('iconst_0','iconst_1'),next[2]),-1);
  assert.equal(zeroIndentCalls(bytecode.replace('Method newParagraph','Method scan$newParagraph'),next[2]),0);
});
