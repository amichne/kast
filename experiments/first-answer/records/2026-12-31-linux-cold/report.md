# First correct, complete answer

- Design: `sha256:54db1e811c6ed8cf7c16e4129c4042f6cdb484707b7a7c7e70342b458d1e6f18`
- Kast build: `d1b2a2601dcadb6753424cae0ba7628f006e7005`
- Harness: `196ec5dd2bb156ef0ffc13117968e3d537bb5897`
- Runner image: `20261129.29.1`
- Machine: `Linux x86_64, 4 cores`

All times are seconds. A summary is the median and, in parentheses, the range. Only `MATCHED` trials have a time.

| Subject | Revision | Arm | Valid | First answer | Each time | Install | Wait and answer | Gradle import | Indexing | Received GiB | Peak memory GiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| kast | base | cold | 6 of 6 | 417 (338 to 520) | 520, 436, 377, 338, 399, 436 | 25 (16 to 28) | 390 (322 to 501) | 229 (184 to 300) | 131 (104 to 167) | 2.2 | 8.8 |
| kast | edit | cold | 6 of 6 | 423 (349 to 502) | 473, 352, 462, 349, 385, 502 | 18 (16 to 22) | 406 (330 to 483) | 239 (194 to 276) | 141 (94 to 176) | 2.2 | 8.8 |
| kotlinpoet | base | cold | 6 of 6 | 140 (119 to 176) | 165, 159, 120, 119, 119, 176 | 20 (14 to 37) | 120 (99 to 147) | 62 (54 to 76) | 47 (34 to 57) | 1.0 | 4.7 |
| kotlinpoet | edit | cold | 6 of 6 | 138 (116 to 162) | 134, 160, 116, 140, 162, 136 | 21 (15 to 26) | 113 (101 to 147) | 61 (52 to 75) | 41 (40 to 58) | 1.0 | 4.6 |

The Gradle import and the indexing are stages in the Host log. They are inside `Wait and answer` and can overlap, so do not add them.

## Problems

None. Each planned trial is valid, and the controls, the builds and the answer keys passed.

## Comparison

There is no arm to compare with `cold`.

## Each trial

| Trial | Seconds | Outcome | Started from | Restore receipt | HTTP 429 | Processor | Kernel | Memory GiB |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| kast base cold 1 | 520 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast base cold 2 | 436 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V74 80-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast base cold 3 | 377 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V45 96-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast base cold 4 | 338 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) 6975P-C | 7.0.0-1018-aws | 15.3 |
| kast base cold 5 | 399 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V74 80-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast base cold 6 | 436 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | INTEL(R) XEON(R) PLATINUM 8573C | 7.0.0-1020-azure | 15.6 |
| kast edit cold 1 | 473 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast edit cold 2 | 352 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V45 96-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast edit cold 3 | 462 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kast edit cold 4 | 349 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) 6975P-C | 7.0.0-1018-aws | 15.3 |
| kast edit cold 5 | 385 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) 6975P-C | 7.0.0-1018-aws | 15.3 |
| kast edit cold 6 | 502 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet base cold 1 | 165 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet base cold 2 | 159 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | INTEL(R) XEON(R) PLATINUM 8573C | 7.0.0-1020-azure | 15.6 |
| kotlinpoet base cold 3 | 120 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V45 96-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet base cold 4 | 119 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V45 96-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet base cold 5 | 119 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) 6975P-C | 7.0.0-1018-aws | 15.3 |
| kotlinpoet base cold 6 | 176 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | INTEL(R) XEON(R) PLATINUM 8573C | 7.0.0-1020-azure | 15.6 |
| kotlinpoet edit cold 1 | 134 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V74 80-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet edit cold 2 | 160 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) Platinum 8370C CPU @ 2.80GHz | 7.0.0-1020-azure | 15.6 |
| kotlinpoet edit cold 3 | 116 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | Intel(R) Xeon(R) 6975P-C | 7.0.0-1018-aws | 15.3 |
| kotlinpoet edit cold 4 | 140 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V74 80-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet edit cold 5 | 162 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 7763 64-Core Processor | 7.0.0-1020-azure | 15.6 |
| kotlinpoet edit cold 6 | 136 | MATCHED | NO_ELIGIBLE_DONOR | ABSENT | no | AMD EPYC 9V74 80-Core Processor | 7.0.0-1020-azure | 15.6 |
