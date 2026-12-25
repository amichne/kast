package app;

import java.util.Arrays;

public interface Grade { //#grade
    short level(); //#grade-level

    /** A link such as {@link PlainGrade} names the class, and it calls no constructor. */
    final class PlainGrade implements Grade { //#grade-plain
        private final short level;

        PlainGrade(short level) { //#grade-made
            this.level = level;
        }

        @Override //#grade-plain-level
        public short level() {
            return level;
        }

        static PlainGrade[] all() { //#grade-all
            PlainGrade[] grades = new PlainGrade[1]; //#grade-array
            grades[0] = new PlainGrade((short) 1); //#grade-new
            return grades;
        }
    }

    static long passed(Grade[] grades) { //#grade-passed
        return Arrays.stream(grades).filter(grade -> grade.level() == 1).count(); //#grade-lambda
    }
}
