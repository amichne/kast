# One test that the first source review omitted

In `routes-01`, the first source-only participant found 762 of 763 test paths.
One test, [`memberNameBuilder`](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/test/java/com/squareup/kotlinpoet/FunSpecTest.kt#L1223),
builds a function with a member name and checks the rendered Kotlin text.
Among the five changed declarations is `CodeBlock.Builder.build()`.
The `build()` at line 1228 in the test builds a **function**. The relevant call
to the **code block** builder happens while the test renders that function.

| Caller | Call site | Callee |
| --- | --- | --- |
| `FunSpecTest.memberNameBuilder` | [FunSpecTest.kt 1229](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/test/java/com/squareup/kotlinpoet/FunSpecTest.kt#L1229) | `FunSpec.toString` |
| `FunSpec.toString` | [FunSpec.kt 275](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/FunSpec.kt#L275) | `FunSpec.emit` |
| `FunSpec.emit` | [FunSpec.kt 121](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/FunSpec.kt#L121) | `CodeBlock.of` |
| `CodeBlock.of` | [CodeBlock.kt 481](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/CodeBlock.kt#L481) | [`CodeBlock.Builder.build`](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/CodeBlock.kt#L469) |

One acceptable proof is `T298 F03 K042:1229 K010:275 K010:121 K004:481`.
Other shortest paths also count. The [compiler key](cases/routes.tsv)
contains both calls on the line with `emitCode(CodeBlock.of(...))`.

## Runtime spot check

I ran that one JUnit test on the unmodified KotlinPoet classes with JDK 21.
It passed. The debugger stopped in `CodeBlock.Builder.build` eleven times.
One of the stops had the following stack, shown without the common package
prefix, thousands separators or JUnit frames.

```text
[1] CodeBlock$Builder.build      (CodeBlock.kt:469)
[2] CodeBlock$Companion.of       (CodeBlock.kt:481)
[3] FunSpec.emit$kotlinpoet      (FunSpec.kt:121)
[4] FunSpec.toString             (FunSpec.kt:275)
[5] FunSpecTest.memberNameBuilder (FunSpecTest.kt:1229)
```

This is an inspection of the first omission, chosen after seeing the answer.
It establishes that this test enters the selected method through this path.
It says nothing about how often [static paths](ci-routes.md) execute in
general, or whether a particular change would cause a test to fail.

### Reproduce the stop

After [building the fixture](test-impact.md#reproduce-the-matrix-check), use a
temporary directory and the same JDK. Use only external dependency jars and
the original class directories. The compatibility API must stay off the
runtime classpath.

```sh
build="$RUN/work/kotlinpoet/build"
jars=$(tr ':' '\n' < "$RUN/api/kotlinpoet/build/test.cp" | grep '\.jar$' | paste -sd: -)
cp=".:$build/classes/kotlin/test:$build/classes/java/test:$build/classes/kotlin/main:$build/classes/java/main:$jars"
cat > OneTest.java <<'JAVA'
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import com.squareup.kotlinpoet.FunSpecTest;

public class OneTest {
  public static void main(String[] args) {
    var request = Request.method(FunSpecTest.class, "memberNameBuilder");
    var result = new JUnitCore().run(request);
    if (!result.wasSuccessful() || result.getRunCount() != 1)
      throw new AssertionError(result.getFailures());
    System.out.println("PASS memberNameBuilder");
  }
}
JAVA
javac -proc:none -cp "$cp" OneTest.java
java -ea -cp "$cp" OneTest
jdb -classpath "$cp" OneTest
```

At the debugger prompt enter `stop in com.squareup.kotlinpoet.CodeBlock$Builder.build()`
and `run`. At each stop use `where` followed by `cont`. Look for all five
frames together on a single stop.

## Check every KotlinPoet set

The [registered execution check](ci-routes.md#do-omitted-tests-actually-enter-a-changed-function)
goes beyond that one example. Both the [original](routes-entries-plain.tsv)
and [instrumented](routes-entries.tsv) suites passed 848 JUnit invocations,
covering 803 test declarations. Parameterized classes run a declaration
more than once. Four tests were ignored and 18 belong to an abstract
suite whose two subclasses are ignored. The counts match per test.

Across 18 sets, **9,210 of 10,331** required test selections entered at
least one changed function in their set. Another **1,431** test and set
combinations entered one without a qualifying static path. Runtime calls
may go through constructors, dispatch or longer paths. A static plan
alone would miss these entries even if it scored perfectly.

[The check](route_execution.py) copies the original production source and
asks the Kotlin parser for each function body. It inserts a call at the
start of a block, or wraps an expression in an inline `kotlin.run` with
the call first. The copy uses Kotlin 1.8.21 and the same JVM target and
module name. The original compiled test classes run twice, once per
version, in separate JVMs. Neither run includes the builder migration's
compatibility classes.

[The listener](Trace.java) records hits on the JUnit thread between test
start and finish, including setup and teardown. The table combines all
invocations of the same test. A tag like `routes-01/F03` names the third
change in set 01. All 89 declarations with a body registered at least one
entry. The remaining declaration, `TypeName.copy` at line 88 in set 03,
is abstract. The check makes no attempt to assign override calls to it.
It cannot tell whether a particular change would make a test fail.

In the source screen three of the five omitted selections entered a
changed function. In the timing tracer, none of the five omissions did.
Both are calibration observations. The paired report uses every set
afresh and counts selected tests even when their proofs are wrong.

### Rebuild the entry tables

Use the original [builder fixture](builders.md) with JDK 21. Set `RUN`
to the directory that contains `work/kotlinpoet` and `api/kotlinpoet`.
Choose a new subdirectory for each build.

```sh
python3 route_execution.py rebuild "$RUN" "$RUN/runtime"
cmp "$RUN/runtime/plain.tsv" routes-entries-plain.tsv
cmp "$RUN/runtime/traced.tsv" routes-entries.tsv
```

## The same test in set 02

In both full comparisons the source-only participants omitted this
test on set 02. The two Kast participants submitted **different valid
proofs** for the same change, `CodeBlock.Builder.add`. Both started
at [the test's call to addStatement](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/test/java/com/squareup/kotlinpoet/FunSpecTest.kt#L1227)
and continued through [the function builder](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/FunSpec.kt#L532).
The [code block builder](https://github.com/square/kotlinpoet/blob/cfacd265062785a143e8540eca275999ff78ad43/kotlinpoet/src/main/java/com/squareup/kotlinpoet/CodeBlock.kt#L445-L449)
then calls `add` three times. Each call resolves to the same declaration.
One answer cited line 446, the other line 448. Either is a shortest path.

| Pass | Submitted proof with Kast |
| --- | --- |
| First | `T298 F02 K042:1227 K010:532 K004:446` |
| Reverse order | `T298 F02 K042:1227 K010:532 K004:448` |

The [JUnit trace](routes-entries.tsv) for T298 recorded entries to
F02, F03 and F05 on this set. It records which methods ran. It does
not establish which call site was responsible for each entry. This
example was selected after both passes. See [all sets](ci-routes-results.md).
