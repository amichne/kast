# Call-site oracle sample

This sample is a small Kotlin source tree with its real `javap` output and the call sites expected for each declaration.
It covers overloads, a same-named member of another class, inherited resolution, `$default` bridges, an `inline` function, a lambda caller, an `internal` mangled name, and a synthetic `access$` method for a private member.
Compile with `kotlinc src/sample/*.kt -d out` using `kotlinc` 2.4.21 and a Temurin 25 JDK.
Then run `cd out && javap -c -l -p -s $(find sample -name '*.class' | sort) > ../javap.txt`.
The `javap.txt` file contains only `Compiled from` source names, with no absolute paths.
The file `expected.json` was derived from the Kotlin source independently of the oracle. `javap` was consulted only for descriptors and multi-line call lines.
Each declaration lists its JVM methods, its call sites as `path:line`, and the trap it covers.

A call that the compiler routes through a synthetic `access$` method counts at the line that calls the accessor.
The call to `secret` from the companion object is such a call, so `secret` expects `Formatter.kt:26`.
E6 counted these accessors among the oracle's attribution limits; the oracle credits them since the answer-truth suite.
