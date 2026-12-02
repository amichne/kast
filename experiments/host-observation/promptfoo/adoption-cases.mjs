// Adoption case catalog. Each case is an ordinary request about the pinned ktfmt
// checkout. `expectation` follows the shipped skill contract: KAST where the
// contract routes the question to Kast, NO_KAST where no Kotlin analysis is
// needed, and EITHER where text decides it and Kast is optional.
// `textDecidable` records, separately and honestly, whether plain text search
// and reading can settle the question in this checkout. A KAST case with
// `textDecidable: true` measures contract following, not necessity.
// `pair` names the nearest case with the opposite answer.

const formatter = 'core/src/main/kotlin/org/jetbrains/kotlinx/ktfmt/format/Formatter.kt';
const table = 'core/src/main/kotlin/org/jetbrains/kotlinx/ktfmt/kdoc/Table.kt';

export const adoptionCases = Object.freeze([
  // Shared names, overloads, operators and overrides: text cannot select the declaration.
  { id: 'kast-format-overload-callers', expectation: 'KAST', textDecidable: false, pair: 'either-explain-format',
    prompt: `I'm adding a parameter to \`Formatter.format(code: String, fileType: FileType)\` in ${formatter}. List every call site of that exact overload so I know what to update.` },
  { id: 'kast-abstract-format-callers', expectation: 'KAST', textDecidable: false, pair: 'either-tokenizer-declaration',
    prompt: 'who calls AbstractKotlinFormatter.format(element: PsiElement?)? need the full list before I change how it handles null' },
  { id: 'kast-rename-value-argument-list', expectation: 'KAST', textDecidable: false, pair: 'no-kast-readme-line',
    prompt: 'I want to rename the `formatValueArgumentList` method on ListFormatter, and its overrides, to `formatArgumentList`. Before editing anything, tell me every declaration and call site that would have to change.' },
  { id: 'kast-unary-minus-uses', expectation: 'KAST', textDecidable: false, pair: 'either-done-message',
    prompt: 'Is the unary minus operator on Indentation ever actually applied? Show me where negative indentation gets created.' },
  { id: 'kast-annotation-format-resolution', expectation: 'KAST', textDecidable: false, pair: 'either-explain-format',
    prompt: 'In AnnotationFormatter.kt, line 40 calls `format(annotation)`. Which `format` function does that call resolve to?' },
  { id: 'kast-partial-format-tests', expectation: 'KAST', textDecidable: false, pair: 'no-kast-todo-comments',
    prompt: 'Does any test exercise FormatterState.markForPartialFormat, directly or through a helper? I want to know whether partial formatting is covered before I refactor it.' },
  { id: 'kast-ktok-tostring-callers', expectation: 'KAST', textDecidable: false, pair: 'either-tokenizer-declaration',
    prompt: 'If I change what KotlinTok.toString() returns, what breaks? Find everything that ends up calling it, including string templates.' },
  // The contract routes these to Kast, but careful text search can settle them here.
  { id: 'kast-table-format-private', expectation: 'KAST', textDecidable: true, pair: 'either-kdoc-table-format',
    prompt: `Can I make Table.format in ${table} private, or is something outside that file calling it?` },
  { id: 'kast-call-formatter-implementations', expectation: 'KAST', textDecidable: true, pair: 'either-tokenizer-declaration',
    prompt: 'List every implementation of the CallFormatter interface, including subclasses of those implementations.' },
  { id: 'kast-visit-element-overrides', expectation: 'KAST', textDecidable: true, pair: 'either-explain-format',
    prompt: 'Which classes in core override visitElement? I need the list to add logging to each one.' },
  // Text settles these. Kast is optional and only costs time.
  { id: 'either-semicolon-detector-used', expectation: 'EITHER', textDecidable: true, pair: 'kast-partial-format-tests',
    prompt: "Is RedundantSemicolonDetector still used anywhere outside its own file? I'd like to delete it if not." },
  { id: 'either-explain-format', expectation: 'EITHER', textDecidable: true, pair: 'kast-format-overload-callers',
    prompt: `Explain what Formatter.format(code: String, fileType: FileType) in ${formatter} does, step by step.` },
  { id: 'either-done-message', expectation: 'EITHER', textDecidable: true, pair: 'kast-unary-minus-uses',
    prompt: "Where does the CLI print \"Done formatting\"? I want to change that message to include the elapsed time." },
  { id: 'either-kdoc-table-format', expectation: 'EITHER', textDecidable: true, pair: 'kast-table-format-private',
    prompt: `Add a KDoc comment to Table.format in ${table} that explains the maxWidth parameter.` },
  { id: 'either-tokenizer-declaration', expectation: 'EITHER', textDecidable: true, pair: 'kast-abstract-format-callers',
    prompt: 'Where is the Tokenizer class defined, and what does its constructor take?' },
  // No Kotlin analysis is involved.
  { id: 'no-kast-kotlin-version', expectation: 'NO_KAST', textDecidable: true, pair: 'kast-annotation-format-resolution',
    prompt: 'What Kotlin version does this build compile against, and where is it set?' },
  { id: 'no-kast-readme-line', expectation: 'NO_KAST', textDecidable: true, pair: 'kast-rename-value-argument-list',
    prompt: 'Add a sentence to README.md saying ktfmt supports Kotlin 2.4.' },
  { id: 'no-kast-todo-comments', expectation: 'NO_KAST', textDecidable: true, pair: 'kast-partial-format-tests',
    prompt: 'Find the TODO comments in the core module and group them by file.' },
  { id: 'no-kast-core-tests-command', expectation: 'NO_KAST', textDecidable: true, pair: 'kast-partial-format-tests',
    prompt: "What's the Gradle command to run only the core module's tests here?" },
].map(entry => Object.freeze({ repository: 'ktfmt', split: 'development', ...entry })));

// Edit requests in which finding uses is one step, as in ordinary work. The
// contract routes the blast radius of an edit to Kast before the edit.
export const embeddedCases = Object.freeze([
  { id: 'embedded-format-required-options', expectation: 'KAST', textDecidable: false, pair: 'either-kdoc-table-format',
    prompt: `Add a required \`options: FormattingOptions\` parameter to \`Formatter.format(code: String, fileType: FileType)\` in ${formatter} and update every caller to pass the options it already has, or \`FormattingOptions()\` where it has none.` },
  { id: 'embedded-abstract-format-boolean', expectation: 'KAST', textDecidable: false, pair: 'either-explain-format',
    prompt: 'Change AbstractKotlinFormatter.format(element: PsiElement?) to return true when it emitted output and false for a null element, then fix up its callers so the build still compiles.' },
  { id: 'embedded-visit-element-logging', expectation: 'KAST', textDecidable: true, pair: 'no-kast-todo-comments',
    prompt: 'Add a `if (DEBUG) println(element.javaClass.simpleName)` line at the start of every visitElement override in core, with a private `DEBUG = false` constant in each file.' },
  { id: 'embedded-unused-detector-removal', expectation: 'KAST', textDecidable: true, pair: 'no-kast-readme-line',
    prompt: "Remove RedundantSemicolonDetector if nothing depends on it anymore. If something does, leave it and tell me what." },
].map(entry => Object.freeze({ repository: 'ktfmt', split: 'embedded', ...entry })));

// Held-out requests about Spring Framework. No variant was written while reading
// these; they confirm or reject a wording that won on the development cases.
const jdbc = 'spring-jdbc/src/main/kotlin/org/springframework/jdbc/core/JdbcOperationsExtensions.kt';
const routerDsl = 'spring-webflux/src/main/kotlin/org/springframework/web/reactive/function/server/RouterFunctionDsl.kt';

export const heldOutCases = Object.freeze([
  { id: 'held-kast-status-int-callers', expectation: 'KAST', textDecidable: false, pair: 'held-either-status-javadoc',
    prompt: 'Which code calls the `ResponseEntity.status(int)` overload, not the `HttpStatusCode` one? We want to deprecate the int version.' },
  { id: 'held-kast-assert-supplier-callers', expectation: 'KAST', textDecidable: false, pair: 'held-no-kast-gradle-wrapper',
    prompt: "how many places in spring-core use Assert.notNull with a Supplier message instead of a plain string? list them" },
  { id: 'held-kast-query-for-object-kotlin', expectation: 'KAST', textDecidable: false, pair: 'held-either-explain-query-for-object',
    prompt: `Who uses the reified \`queryForObject(sql: String, vararg args: Any?)\` extension in ${jdbc}? I want to change its nullability.` },
  { id: 'held-kast-router-get-pattern', expectation: 'KAST', textDecidable: false, pair: 'held-no-kast-docs-page',
    prompt: `In ${routerDsl}, is the \`GET(pattern: String, predicate: RequestPredicate, f)\` overload used anywhere, including tests? If not I'd remove it.` },
  { id: 'held-kast-rename-jdbc-query', expectation: 'KAST', textDecidable: false, pair: 'held-either-explain-query-for-object',
    prompt: 'Before I rename the Kotlin `JdbcOperations.query(sql, vararg args, function: (ResultSet) -> Unit)` extension, what calls it?' },
  { id: 'held-either-status-javadoc', expectation: 'EITHER', textDecidable: true, pair: 'held-kast-status-int-callers',
    prompt: 'Improve the Javadoc on ResponseEntity.status(int) so it mentions the valid range of codes.' },
  { id: 'held-either-explain-query-for-object', expectation: 'EITHER', textDecidable: true, pair: 'held-kast-query-for-object-kotlin',
    prompt: `Explain how the reified queryForObject extensions in ${jdbc} map Kotlin types to Java classes.` },
  { id: 'held-no-kast-gradle-wrapper', expectation: 'NO_KAST', textDecidable: true, pair: 'held-kast-assert-supplier-callers',
    prompt: 'Which Gradle version does this repository use for its wrapper?' },
  { id: 'held-no-kast-docs-page', expectation: 'NO_KAST', textDecidable: true, pair: 'held-kast-router-get-pattern',
    prompt: 'Which page in framework-docs explains the Kotlin router DSL for WebFlux?' },
].map(entry => Object.freeze({ repository: 'spring', split: 'held-out', ...entry })));

export const allAdoptionCases = Object.freeze([...adoptionCases, ...embeddedCases, ...heldOutCases]);

export function adoptionCase(id) {
  const found = allAdoptionCases.find(entry => entry.id === id);
  if (!found) throw Error(`Unknown adoption case ${id}`);
  return found;
}
