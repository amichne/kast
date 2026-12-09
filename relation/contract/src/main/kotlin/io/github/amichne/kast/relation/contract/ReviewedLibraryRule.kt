package io.github.amichne.kast.relation.contract

/** The compiler contract describes invocation independently of the reviewed result rule. */
sealed interface ReviewedCallbackInvocationEvidence {
    data object Unestablished : ReviewedCallbackInvocationEvidence

    data class Declared internal constructor(val binding: DeclaredCallbackValueBinding) :
        ReviewedCallbackInvocationEvidence
}

/** A closed operation set separates callback returns from receiver identity. */
enum class ReviewedLibraryOperation {
    ITERABLE_MAP,
    ITERABLE_GROUP_BY,
    ITERABLE_GROUP_BY_TRANSFORM,
    ITERABLE_FILTER,
    ITERABLE_MAP_NOT_NULL,
    MAP_VALUES,
    MAP_ENTRY_KEY,
    MAP_ENTRY_VALUE,
    MAP_ENTRY_COMPONENT1,
    MAP_ENTRY_COMPONENT2,
    ITERABLE_SORTED_BY,
    ITERABLE_ASSOCIATE,
    SINGLETON_LIST,
    SINGLETON_SET,
    INT_MIN,
    INT_MAX,
    TO,
    PAIR_CONSTRUCTOR,
    PAIR_FIRST,
    PAIR_SECOND,
    RUN_TOP_LEVEL,
    RUN_RECEIVER,
    WITH,
    APPLY,
    LET,
    ALSO,
}

/** Each reviewed rule belongs to one operation and an exact artifact pair. */
enum class ReviewedLibraryRule(override val operation: ReviewedLibraryOperation) : ReviewedRuleEvidence {
    KOTLIN_2_3_0_MAP_ENTRY_COMPONENT1_V1(ReviewedLibraryOperation.MAP_ENTRY_COMPONENT1),
    KOTLIN_2_3_0_MAP_ENTRY_COMPONENT2_V1(ReviewedLibraryOperation.MAP_ENTRY_COMPONENT2),
    KOTLIN_2_3_0_MAP_VALUES_V1(ReviewedLibraryOperation.MAP_VALUES),
    KOTLIN_2_3_0_ITERABLE_FILTER_V1(ReviewedLibraryOperation.ITERABLE_FILTER),
    KOTLIN_2_3_0_ITERABLE_MAP_NOT_NULL_V1(ReviewedLibraryOperation.ITERABLE_MAP_NOT_NULL),
    KOTLIN_2_3_0_ITERABLE_GROUP_BY_V1(ReviewedLibraryOperation.ITERABLE_GROUP_BY),
    KOTLIN_2_3_0_ITERABLE_GROUP_BY_TRANSFORM_V1(ReviewedLibraryOperation.ITERABLE_GROUP_BY_TRANSFORM),
    KOTLIN_2_3_0_ITERABLE_MAP_V1(ReviewedLibraryOperation.ITERABLE_MAP),
    KOTLIN_2_4_21_ITERABLE_MAP_V1(ReviewedLibraryOperation.ITERABLE_MAP),
    KOTLIN_2_3_0_RUN_TOP_LEVEL_V1(ReviewedLibraryOperation.RUN_TOP_LEVEL),
    KOTLIN_2_3_0_RUN_RECEIVER_V1(ReviewedLibraryOperation.RUN_RECEIVER),
    KOTLIN_2_3_0_WITH_V1(ReviewedLibraryOperation.WITH),
    KOTLIN_2_3_0_APPLY_V1(ReviewedLibraryOperation.APPLY),
    KOTLIN_2_3_0_LET_V1(ReviewedLibraryOperation.LET),
    KOTLIN_2_3_0_ALSO_V1(ReviewedLibraryOperation.ALSO),
    KOTLIN_2_3_0_ITERABLE_SORTED_BY_V1(ReviewedLibraryOperation.ITERABLE_SORTED_BY),
    KOTLIN_2_3_0_ITERABLE_ASSOCIATE_V1(ReviewedLibraryOperation.ITERABLE_ASSOCIATE),
    KOTLIN_2_3_0_SINGLETON_LIST_V1(ReviewedLibraryOperation.SINGLETON_LIST),
    KOTLIN_2_4_21_SINGLETON_LIST_V1(ReviewedLibraryOperation.SINGLETON_LIST),
    KOTLIN_2_3_0_SINGLETON_SET_V1(ReviewedLibraryOperation.SINGLETON_SET),
    KOTLIN_2_4_21_SINGLETON_SET_V1(ReviewedLibraryOperation.SINGLETON_SET),
    KOTLIN_2_3_0_INT_MIN_V1(ReviewedLibraryOperation.INT_MIN),
    KOTLIN_2_3_0_INT_MAX_V1(ReviewedLibraryOperation.INT_MAX),
    KOTLIN_2_4_21_INT_MIN_V1(ReviewedLibraryOperation.INT_MIN),
    KOTLIN_2_4_21_INT_MAX_V1(ReviewedLibraryOperation.INT_MAX),
    KOTLIN_2_3_0_TO_V1(ReviewedLibraryOperation.TO),
    KOTLIN_2_3_0_PAIR_CONSTRUCTOR_V1(ReviewedLibraryOperation.PAIR_CONSTRUCTOR),
    KOTLIN_2_3_0_PAIR_FIRST_V1(ReviewedLibraryOperation.PAIR_FIRST),
    KOTLIN_2_3_0_PAIR_SECOND_V1(ReviewedLibraryOperation.PAIR_SECOND);

    val sourceEntry: String
        get() =
            when (this) {
                KOTLIN_2_3_0_SINGLETON_SET_V1 -> "jvmMain/kotlin/collections/SetsJVM.kt"
                KOTLIN_2_4_21_SINGLETON_SET_V1 -> "jvmMain/kotlin/collections/SetsJVM.kt"
                KOTLIN_2_3_0_SINGLETON_LIST_V1 -> "jvmMain/kotlin/collections/CollectionsJVM.kt"
                KOTLIN_2_4_21_SINGLETON_LIST_V1 -> "jvmMain/kotlin/collections/CollectionsJVM.kt"
                KOTLIN_2_3_0_INT_MIN_V1,
                KOTLIN_2_3_0_INT_MAX_V1,
                KOTLIN_2_4_21_INT_MIN_V1,
                KOTLIN_2_4_21_INT_MAX_V1 -> "jvmMain/kotlin/util/MathJVM.kt"
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT1_V1,
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT2_V1,
                KOTLIN_2_3_0_MAP_VALUES_V1 -> "commonMain/kotlin/collections/Maps.kt"
                KOTLIN_2_3_0_TO_V1 -> "commonMain/kotlin/util/Tuples.kt"
                KOTLIN_2_3_0_PAIR_CONSTRUCTOR_V1,
                KOTLIN_2_3_0_PAIR_FIRST_V1,
                KOTLIN_2_3_0_PAIR_SECOND_V1 -> "commonMain/kotlin/util/Tuples.kt"
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_V1,
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_TRANSFORM_V1,
                KOTLIN_2_3_0_ITERABLE_FILTER_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_NOT_NULL_V1,
                KOTLIN_2_3_0_ITERABLE_SORTED_BY_V1,
                KOTLIN_2_3_0_ITERABLE_ASSOCIATE_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_V1,
                KOTLIN_2_4_21_ITERABLE_MAP_V1 -> "commonMain/generated/_Collections.kt"
                KOTLIN_2_3_0_RUN_TOP_LEVEL_V1,
                KOTLIN_2_3_0_RUN_RECEIVER_V1,
                KOTLIN_2_3_0_WITH_V1,
                KOTLIN_2_3_0_APPLY_V1,
                KOTLIN_2_3_0_LET_V1,
                KOTLIN_2_3_0_ALSO_V1 -> "commonMain/kotlin/util/Standard.kt"
            }

    val sourceEntrySha256: String
        get() =
            when (this) {
                KOTLIN_2_3_0_SINGLETON_SET_V1 -> "d3f30c4be665c3ab1a5482b9b7b901460da38bc04722f4f7c0398beaeb03a7ae"
                KOTLIN_2_4_21_SINGLETON_SET_V1 -> "d3f30c4be665c3ab1a5482b9b7b901460da38bc04722f4f7c0398beaeb03a7ae"
                KOTLIN_2_3_0_SINGLETON_LIST_V1 -> "e5f4e656294a8a9554df3ccf109eb27b5826d15bf0543f0449b1cd743a9f3919"
                KOTLIN_2_4_21_SINGLETON_LIST_V1 -> "e5f4e656294a8a9554df3ccf109eb27b5826d15bf0543f0449b1cd743a9f3919"
                KOTLIN_2_3_0_INT_MIN_V1,
                KOTLIN_2_3_0_INT_MAX_V1 -> "0c421ce335e168edf1ad14c8b1bb97e0051b61573e9ead4700569d1f2014dd65"
                KOTLIN_2_4_21_INT_MIN_V1,
                KOTLIN_2_4_21_INT_MAX_V1 -> "6d7e734fc889f6eefd52be265a159f6309bbd558d1594390b01fc9ec56594db7"
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT1_V1,
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT2_V1,
                KOTLIN_2_3_0_MAP_VALUES_V1 -> "1eed0a8e3180aa82e46bcb0049efcaa80c4b6bdee50aef9754b848ee171cdde7"
                KOTLIN_2_3_0_TO_V1 -> "1eaf3b3334dbd646a6b93dbe31db7adba72fdb92e8a5d3ea6b249aff5a7d9e9f"
                KOTLIN_2_3_0_PAIR_CONSTRUCTOR_V1,
                KOTLIN_2_3_0_PAIR_FIRST_V1,
                KOTLIN_2_3_0_PAIR_SECOND_V1 -> "1eaf3b3334dbd646a6b93dbe31db7adba72fdb92e8a5d3ea6b249aff5a7d9e9f"
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_V1,
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_TRANSFORM_V1,
                KOTLIN_2_3_0_ITERABLE_FILTER_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_NOT_NULL_V1,
                KOTLIN_2_3_0_ITERABLE_SORTED_BY_V1,
                KOTLIN_2_3_0_ITERABLE_ASSOCIATE_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_V1 -> "03b2c7e97271674123941c6d1df5f95a8511d7b1d543fd41d4523af6c15e2970"
                KOTLIN_2_4_21_ITERABLE_MAP_V1 -> "aad6a5398189369be27f65952a5f2c935e3bf00d166e2046a0fb4be0d007a85c"
                KOTLIN_2_3_0_RUN_TOP_LEVEL_V1,
                KOTLIN_2_3_0_RUN_RECEIVER_V1,
                KOTLIN_2_3_0_WITH_V1,
                KOTLIN_2_3_0_APPLY_V1,
                KOTLIN_2_3_0_LET_V1,
                KOTLIN_2_3_0_ALSO_V1 -> "86b7320d868d66492d277ebb5d5d8ad78da074d592dacf32f186a83d8d3196a0"
            }

    val facadeSha256: String
        get() =
            when (this) {
                KOTLIN_2_3_0_SINGLETON_SET_V1 -> "36dd0e86dc2647e865129347b56baa6c1b5a13a35cbfa78506788eacf70955e8"
                KOTLIN_2_4_21_SINGLETON_SET_V1 -> "58d711a7618b4cf52f63c2132ac7b716e9e26b70de161a06c4069093bac76f51"
                KOTLIN_2_3_0_SINGLETON_LIST_V1 -> "516c679f0309fb8a7058dfc33da4f11a4d0b5eab6de8f2225ff15a9ff3e88770"
                KOTLIN_2_4_21_SINGLETON_LIST_V1 -> "7f74e68459e9c8ae6c69510014b6fe0f565b9389ddbe5acb5e181dd773558878"
                KOTLIN_2_3_0_INT_MIN_V1,
                KOTLIN_2_3_0_INT_MAX_V1 -> "c2eb7500418621b056742a4455f61d036be67d9229fa7abba42662decc480fff"
                KOTLIN_2_4_21_INT_MIN_V1,
                KOTLIN_2_4_21_INT_MAX_V1 -> "b9df8f1a791de8216105a6eccf3c5d7d4cd41fae107be87615dcbd390d17c411"
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT1_V1,
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT2_V1,
                KOTLIN_2_3_0_MAP_VALUES_V1 -> "520e0f6d39db8a20da2ae0b5098ec91be861892695db7a40fef3480a1a7a80b4"
                KOTLIN_2_3_0_TO_V1 -> "7d7ae7592527ece70344f2aed7d546c4c44085472154b88fd2e119fef0cd82b0"
                KOTLIN_2_3_0_PAIR_CONSTRUCTOR_V1,
                KOTLIN_2_3_0_PAIR_FIRST_V1,
                KOTLIN_2_3_0_PAIR_SECOND_V1 -> "8fed0fa88eb2df5723812a95330dee6bc91fd66b13906acb7906f9a813da9736"
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_V1,
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_TRANSFORM_V1,
                KOTLIN_2_3_0_ITERABLE_FILTER_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_NOT_NULL_V1,
                KOTLIN_2_3_0_ITERABLE_SORTED_BY_V1,
                KOTLIN_2_3_0_ITERABLE_ASSOCIATE_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_V1 -> "516c679f0309fb8a7058dfc33da4f11a4d0b5eab6de8f2225ff15a9ff3e88770"
                KOTLIN_2_4_21_ITERABLE_MAP_V1 -> "7f74e68459e9c8ae6c69510014b6fe0f565b9389ddbe5acb5e181dd773558878"
                KOTLIN_2_3_0_RUN_TOP_LEVEL_V1,
                KOTLIN_2_3_0_RUN_RECEIVER_V1,
                KOTLIN_2_3_0_WITH_V1,
                KOTLIN_2_3_0_APPLY_V1,
                KOTLIN_2_3_0_LET_V1,
                KOTLIN_2_3_0_ALSO_V1 -> "f7d71cc1a37a29843d8e3a0b660afa358bdf0f8ac3ffb566a0e79c004f7ffd05"
            }

    val implementationSha256: String
        get() =
            when (this) {
                KOTLIN_2_3_0_SINGLETON_SET_V1 -> "25cb27477e1cb7b46991b812f573fe688145adbbae4d1f963dd6f24a8c02cabe"
                KOTLIN_2_4_21_SINGLETON_SET_V1 -> "c5be4eeef39c0e59917217e356ddd223783ee4825261f7012c557ded96465304"
                KOTLIN_2_3_0_SINGLETON_LIST_V1 -> "9a2b2e35863827f6d807fa453bd14e4f52de2022bd014049daa739ae35004079"
                KOTLIN_2_4_21_SINGLETON_LIST_V1 -> "eccdad289a9f6976adc9959f3a95f3c598b60f7cdd07a1d6376724d6aad6c66d"
                KOTLIN_2_3_0_INT_MIN_V1,
                KOTLIN_2_3_0_INT_MAX_V1 -> "f000877b92e7659d1cd653b800e6193b408c672bda77e46f5b3ab931a59d229f"
                KOTLIN_2_4_21_INT_MIN_V1,
                KOTLIN_2_4_21_INT_MAX_V1 -> "20129dc3f32ff4ce98c7b310b939c20f72568e71a18393f824fec7f037a3b03a"
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT1_V1,
                KOTLIN_2_3_0_MAP_ENTRY_COMPONENT2_V1,
                KOTLIN_2_3_0_MAP_VALUES_V1 -> "bb2bb2582743754096256a7cb4cd3a219bfb498a0de1a12f725e7e999227d389"
                KOTLIN_2_3_0_TO_V1 -> "7d7ae7592527ece70344f2aed7d546c4c44085472154b88fd2e119fef0cd82b0"
                KOTLIN_2_3_0_PAIR_CONSTRUCTOR_V1,
                KOTLIN_2_3_0_PAIR_FIRST_V1,
                KOTLIN_2_3_0_PAIR_SECOND_V1 -> "8fed0fa88eb2df5723812a95330dee6bc91fd66b13906acb7906f9a813da9736"
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_V1,
                KOTLIN_2_3_0_ITERABLE_GROUP_BY_TRANSFORM_V1,
                KOTLIN_2_3_0_ITERABLE_FILTER_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_NOT_NULL_V1,
                KOTLIN_2_3_0_ITERABLE_SORTED_BY_V1,
                KOTLIN_2_3_0_ITERABLE_ASSOCIATE_V1,
                KOTLIN_2_3_0_ITERABLE_MAP_V1 -> "fb24111a87f4e45b9a082ea1666dd33eb04d7ce979b24fde34fcb6d229371e39"
                KOTLIN_2_4_21_ITERABLE_MAP_V1 -> "e5afca255b864c70152adeeecd88367f5477966ab26bd16f8db2b5c56c995296"
                KOTLIN_2_3_0_RUN_TOP_LEVEL_V1,
                KOTLIN_2_3_0_RUN_RECEIVER_V1,
                KOTLIN_2_3_0_WITH_V1,
                KOTLIN_2_3_0_APPLY_V1,
                KOTLIN_2_3_0_LET_V1,
                KOTLIN_2_3_0_ALSO_V1 -> "bfdad3872af89a51041163c03afda592baea4e394a8b1665de5b7547f4f43ce0"
            }
}
