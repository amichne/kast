// Automatic-discovery suite for Codex hosts. The case catalog and grade are
// shared with the Claude Code suite; only event extraction and process hosting
// differ.
import { allAdoptionCases } from './adoption-cases.mjs';
import AdoptionCodexProvider from './adoption-codex-provider.mjs';
import { gradeAdoption } from './adoption-trace.mjs';

const split = process.env.KAST_ADOPTION_SPLIT ?? 'development';
if (!['development', 'embedded', 'held-out', 'all'].includes(split)) throw Error(`Unknown KAST_ADOPTION_SPLIT ${split}`);
const requestedCaseIds = process.env.KAST_ADOPTION_CASE_IDS?.split(',').map(id => id.trim()).filter(Boolean);
const adoptionCases = allAdoptionCases.filter(entry =>
  (split === 'all' || entry.split === split) && (!requestedCaseIds || requestedCaseIds.includes(entry.id)));
const variants = (process.env.KAST_ADOPTION_VARIANTS ?? 'baseline').split(',').map(name => name.trim()).filter(Boolean);
const provider = new AdoptionCodexProvider();

export default {
  description: 'Kast adoption in Codex sessions on pinned Gradle fixtures',
  sharing: false,
  providers: [{ id: () => provider.id(), handlesOwnRetries: true, callApi: (prompt, context) => provider.callApi(prompt, context) }],
  prompts: ['{{caseId}}'],
  evaluateOptions: { cache: false, maxConcurrency: Number(process.env.KAST_ADOPTION_CONCURRENCY ?? 4) },
  tests: variants.flatMap(variant => adoptionCases.map(entry => ({
    description: `${entry.id} / ${variant}`,
    vars: { caseId: entry.id, variant },
    assert: [{
      type: 'javascript',
      metric: `adoption-${entry.expectation.toLowerCase()}`,
      value: (_output, { providerResponse }) => gradeAdoption(entry.expectation, providerResponse?.metadata ?? {}),
    }],
  }))),
};
