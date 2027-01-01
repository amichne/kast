# Closure oracle: is each complete list complete?

[The compiler oracle](compiler-oracle.md) grades `kast uses`. This test grades the other lists that Kast calls complete, and
the edits that Kast verifies, on the same http4k checkout. No expected value comes from Kast.

## Results on Kast 1.1.0, 1 January 2027

[Kast 1.1.0](compiler-oracle.md#results-on-kast-110-1-january-2027) reports 0.0.6608. Workspace: http4k
`3200e87303028fd098792f49eca11711aa678037`, with [the source that its build generates](compiler-oracle.md#where-kast-declines).

### No complete list is wrong

The table is the result after [one correction by hand](#the-one-list-that-the-program-reported-as-wrong). The program itself counts 587
exact `callees`, 2,112 exact lists and 1 wrong list.

| List | Questions | Complete and exact | Complete and wrong | Not complete |
| --- | ---: | ---: | ---: | ---: |
| `callers` | 673 | 538 | **0** | 135 |
| `callees` | 941 | 588 | **0** | 353 |
| `implementations` of types and members | 123 | 122 | **0** | 1 |
| `implementations --supers` | 546 | 480 | **0** | 66 |
| `uses --dispatch` | 98 | 63 | **0** | 35 |
| `find` of a name with no declaration | 225 | 153 | **0** | 72 |
| References from one module to another | 196 | 169 | **0** | 27 |
| **All** | **2,802** | **2,113** | **0** | **689** |

- No answer that Kast called incomplete held a wrong row.
- The exact lists hold 929 callers, 955 callees, 270 implementations, 94 overridden members and 247 calls through an interface.
  352 of the exact `callers` answers have at least one caller, and 186 are complete and empty.
- In the module references, Kast named three files that the class files do not show, and it is right in each. The imports of
  `ConfigurableJacksonYaml.kt` in `core/format/jackson-yaml` name inline functions of `core/format/jackson`.
  `HttpRebindProtection.kt` and `poly.kt` in `core/realtime-core` import `org.http4k.core.Filter`. This import also names the function
  `Filter(security: Security)` that `core/security/core` declares in the same package.
- 77 more names that `find` looked for have a declaration. They are not claims of absence, so the table leaves them out.

### The one list that the program reported as wrong

The program compares the callees of `BasicAuth.invoke(realm, user, password)`, `ServerFilters.kt:171`, with the class files, and
reported Kast's list as wrong. Its body is `this(realm, Credentials(user, password))`. We read the source and the bytecode:

- Kast names `invoke(String, Credentials)`, line 176, and the constructor of `Credentials`.
- The class file calls `invoke:(Ljava/lang/String;Lorg/http4k/core/Credentials;)Lorg/http4k/core/Filter;`, so Kast is right.
- The program expected the overload at line 157. The overload at line 176 has one body line without the word `invoke`, so the
  [forwarder rule](README.md#oracle-corrections) took it for code of the compiler and followed its call to line 157.

The program stays as it was for this run. Kast 1.0.2 left this answer open, so the fault did not show before.

### Where Kast declines

- `callees`, 353: in 279 the caller invokes a function value, or passes one, and the source does not show what then runs. The other 74
  hold a construct that Kast does not list, or a call that does not resolve.
- `callers`, 135: 64 need proof of who runs a lambda. 71 have a candidate that Kast could not classify.
- Overridden members, 66: they override a member of a library, such as `toString`, and Kast lists members of the source only.
- Absent names, 72: the word occurs in a comment, a string or a local declaration.
- Module references, 27: one of the two modules is `gradle/gradle-plugins`, an included build that holds only build logic.

### No verified edit is wrong

`edit_oracle.py` adds one member to a type of `core/core` in 136 ways, with `kast edit add-declaration`. In 68 of them, an existing
extension function becomes a member of the same name, so existing calls can move to the new member. The other 68 are the same members
under a name that no source holds. Gradle then compiles each edit without Kast. The test reads the calls of each existing method from
the class files, in order, before and after the edit. One call that goes to another method shows as a moved call.

| What Kast decided | Edits | What Gradle and the class files show |
| --- | ---: | --- |
| Verified | 24 | All 24 compile. None moves an existing call. |
| Refused: existing code would call the new member, or Kast could not rule it out | 23 | 20 move existing calls, and 1 does not compile. In the other 2, the code that Kast protects is in a module that this build does not compile. |
| Refused: the edit does not compile | 85 | None of the 85 compiles. |
| Refused: the type has no body to edit | 4 | 2 compile and 2 do not. |

No edit that moves an existing call was verified. After each refusal, the file had its original content.

## Sources of the expected values

| List | Expected value |
| --- | --- |
| `callers` | The frozen compiler probes give the call sites. The method that holds each call in the class files gives the caller. |
| `callees` | The same calls, read from the caller's side, for the 941 functions of the inventory. |
| `implementations`, `--supers` | The type hierarchy and the method tables of the class files. The line of each member tells one overload from another. |
| `uses --dispatch` | The call sites of the function, of each function above it and of each function that overrides it. |
| Absent names | A text search for a declaration of the name in every Kotlin and Java source of the checkout. 151 of the 153 names are in no source, and 2 are there only as text. |
| Module references | The types that the class files of one module name in the other module. The class files do not hold an import, a constant or a type argument, so Kast can name more files. The check is that no file is missing. |

`callees` can also list declarations that the inventory leaves out, such as properties and library functions. This test does not grade those rows.
[The closure cases](README.md#closure-cases) grade them on small projects.

## Commands

```sh
python3 closure_oracle.py ask --inventory INVENTORY.json --frozen cases/compiler-http4k-core.json --checkout CHECKOUT \
    --relation callers --relation callees --relation implementations --relation supers --relation dispatch \
    --relation absence --relation boundary --jobs 3 --timeout 120 --out ANSWERS.jsonl
python3 closure_oracle.py report --inventory INVENTORY.json --frozen cases/compiler-http4k-core.json --checkout CHECKOUT \
    --answers ANSWERS.jsonl --out ROWS.json
python3 edit_oracle.py ask --checkout CHECKOUT --cases 68 --out EDITS.jsonl
python3 edit_oracle.py compile --checkout CHECKOUT --cases 68 --task :http4k-core:compileTestKotlin \
    --task :http4k-core:compileTestJava --out COMPILED.jsonl
python3 edit_oracle.py report --answers EDITS.jsonl --compiled COMPILED.jsonl
```

The checkout must hold the class files of the compiled scope, and no others. Run `./gradlew kspKotlin` for the generated source, then
delete the class files that it writes for other modules. Stop the Kast Host before `compile`: on 16 GB of memory, the Host and Gradle
do not fit together. The run used a cloud container with 4 processors and 16 GB of memory. `closure_oracle.py ask` took 24 minutes.
