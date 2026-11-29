import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { runChange } from './change-participant.mjs';
import { catalog } from './change-freeze.mjs';

const frozen = JSON.parse(readFileSync(process.env.KAST_CHANGE_FROZEN,'utf8'));
if (frozen.revision !== catalog.revision) throw Error('FROZEN_REVISION_MISMATCH');
const models = ['gpt-6-luna','gpt-6.2-sol','claude-sonnet-5-5'];
const selected = process.env.KAST_CHANGE_CASES.split(',');
const tasks = selected.map(id => {
  const task = frozen.cases.find(row => row.id === id);
  if (!task) throw Error('FROZEN_CASE_MISSING');
  return task;
});
const ordinal = Number(process.env.KAST_CHANGE_REPEAT);
const pilot = process.env.KAST_CHANGE_MODE === 'pilot';
const provider = {
  id:()=> 'kast:upstream-changes',
  handlesOwnRetries:true,
  async callApi(prompt,context) {
    const {caseId,model,arm}=context.vars;
    const task=tasks.find(t=>t.id===caseId);
    if (!task || task.prompt!==prompt) throw Error('PARTICIPANT_REQUEST_REJECTED');
    const out=join(process.env.KAST_CHANGE_OUT,[caseId,model,arm].join('.'));
    const evidence=await runChange({frozen,id:caseId,model,arm,ordinal,corpus:process.env.KAST_CHANGE_CORPUS,
      pool:process.env.KAST_CHANGE_POOL,warm:join(process.env.KAST_CHANGE_POOL,'ktfmt'),out});
    const response={output:evidence.grade?.reason ?? 'UNASSESSED',metadata:evidence};
    if (evidence.error) response.error=evidence.error.stage+'_'+evidence.error.reason;
    if (evidence.tokenUsage) response.tokenUsage=evidence.tokenUsage;
    if (evidence.cost!=null) response.cost=evidence.cost;
    return response;
  },
};
export default {
  description:'Upstream ktfmt change tasks',providers:[provider],prompts:['{{task}}'],sharing:false,
  evaluateOptions:{cache:false,maxConcurrency:1},
  tests:tasks.flatMap((t,i)=>models.flatMap((model,m)=>{
    const arms=pilot?['source']:(i+m+ordinal)%2?['kast','source']:['source','kast'];
    return arms.map(arm=>({description:[t.id,model,arm].join(' / '),
      vars:{caseId:t.id,model,arm,task:t.prompt},options:{disableVarExpansion:true},
      assert:[{type:'javascript',metric:'oracle',value:(_output,ctx)=>{
        const evidence=ctx.providerResponse.metadata;
        const pass=!evidence.error && evidence.grade?.pass===true;
        return {pass,score:Number(pass),reason:evidence.grade?.reason ?? 'Unassessed'};
      }}]}));
  })),
};
