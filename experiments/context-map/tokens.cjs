// One tokenizer per catalog. Encode the complete UTF-8 responses as ordinary text.
const {readFileSync} = require('node:fs');
const {getEncoding} = require('js-tiktoken');
const encoder = getEncoding('o200k_base');
const bodies = JSON.parse(readFileSync(0, 'utf8'));
for (const body of bodies) {
  console.log(encoder.encode(body, [], []).length);
}
