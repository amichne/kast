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
