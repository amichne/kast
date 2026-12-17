// Count the o200k_base tokens of each UTF-8 text that standard input lists as a JSON array, one count per line.
const {readFileSync} = require('node:fs');
const {getEncoding} = require('js-tiktoken');
const encoder = getEncoding('o200k_base');
const bodies = JSON.parse(readFileSync(0, 'utf8'));
for (const body of bodies) {
  console.log(encoder.encode(body, [], []).length);
}
