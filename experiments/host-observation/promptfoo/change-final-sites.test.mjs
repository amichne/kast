import test from 'node:test';
import assert from 'node:assert/strict';
import { compareSites, finalSiteComparison } from './change-final-sites.mjs';
const e=(start,end=start)=>({file:'Builder.kt',start,end});
const a=(line,file='Builder.kt')=>({file,line});
test('aligns overlapping edit hunks without using a site twice',()=>{
  assert.equal(compareSites([e(3,5),e(3)],[a(3),a(4)]).match,true);
  assert.deepEqual(compareSites([e(3),e(3)],[a(3)]).missing,[e(3)]);
});
test('an extra site or a different file fails even if the count is equal',()=>{
  assert.deepEqual(compareSites([e(3)],[a(3),a(4)]).extra,[a(4)]);
  assert.equal(compareSites([e(3)],[a(3,'Other.kt')]).match,false);
});
test('final verification requires current edit, mapped declaration, and the complete exact member site set',()=>{
  const owner='org/jetbrains/kotlinx/ktfmt/kdoc/ParagraphListBuilder';
  const target=[owner,'newParagraph','()Lorg/jetbrains/kotlinx/ktfmt/kdoc/Paragraph;'];
  const task={file:'Builder.kt',first:87,targets:[target],before:{sites:[
    {target,path:'Builder.kt',line:332},{target,path:'Builder.kt',line:340},
    {target:[owner,'scan$newParagraph','(I)V'],path:'Builder.kt',line:390}]}};
  const receipt={path:'Builder.kt',edits:3,preEdit:false,complete:true,first:88,sites:['Builder.kt:333','Builder.kt:341']};
  const hunks={'Builder.kt':[[1,0,2,1]]};
  const grade=r=>finalSiteComparison(task,[r],3,hunks);
  assert.equal(grade(receipt).match,true);
  for (const changes of [{edits:2},{preEdit:true},{complete:false},{first:87},{path:'Other.kt'},{sites:null}])
    assert.equal(grade({...receipt,...changes}).assessed,false);
  assert.equal(grade({...receipt,sites:['Builder.kt:333','Builder.kt:391']}).match,false);
});
