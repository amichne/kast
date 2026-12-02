// Automatic-discovery suite: does a real Claude Code session, with the Kast
// plugin installed the ordinary way, reach for Kast when the skill contract says
// it should, and leave it alone when no Kotlin analysis is needed?
import { allAdoptionCases } from './adoption-cases.mjs';
import AdoptionProvider from './adoption-provider.mjs';
import { gradeAdoption } from './adoption-trace.mjs';

// `development` cases shaped the variants; `held-out` cases confirm them.
const split = process.env.KAST_ADOPTION_SPLIT ?? 'development';
if (!['development', 'embedded', 'held-out', 'all'].includes(split)) throw Error(`Unknown KAST_ADOPTION_SPLIT ${split}`);
const adoptionCases = allAdoptionCases.filter(entry => split === 'all' || entry.split === split);
const variants = (process.env.KAST_ADOPTION_VARIANTS ?? 'baseline').split(',').map(name => name.trim()).filter(Boolean);
const provider = new AdoptionProvider();

export default {
  description: 'Kast adoption in Claude Code sessions on the pinned ktfmt checkout',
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
